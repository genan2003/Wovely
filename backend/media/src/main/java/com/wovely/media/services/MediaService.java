package com.wovely.media.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.media.config.MediaProperties;
import com.wovely.media.models.EMediaPurpose;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;
import com.wovely.media.payload.CreateUploadRequest;
import com.wovely.media.payload.MediaResponse;
import com.wovely.media.payload.UploadTicket;
import com.wovely.media.payload.AttachRequest;
import com.wovely.media.payload.DetachRequest;
import com.wovely.media.payload.ImportRequest;
import com.wovely.media.repository.MediaRepository;
import com.wovely.media.services.ImageSanitizer.RejectedImageException;
import com.wovely.media.services.ImageSanitizer.SanitizedImage;
import com.wovely.media.storage.MediaKeys;
import com.wovely.media.storage.ObjectStore;

/**
 * Upload lifecycle (PLAN.md 8.1): ticket → browser PUTs straight to the store → confirm (validate, strip,
 * re-encode, store) → READY + {@code MediaReady} event. Status changes are guarded {@code findAndModify}s on the
 * expected status, so a confirm racing the expiry job or a delete cannot resurrect anything.
 */
@Service
public class MediaService {

    private static final Logger log = LoggerFactory.getLogger(MediaService.class);
    static final HttpStatus UNPROCESSABLE = HttpStatus.UNPROCESSABLE_CONTENT;

    private final MediaRepository repository;
    private final MongoTemplate mongo;
    private final ObjectStore store;
    private final ImageSanitizer sanitizer;
    private final ImgproxyUrls imgproxy;
    private final ImageFetcher fetcher;
    private final MediaProperties props;
    private final Clock clock;

    public MediaService(MediaRepository repository, MongoTemplate mongo, ObjectStore store, ImageSanitizer sanitizer,
            ImgproxyUrls imgproxy, ImageFetcher fetcher, MediaProperties props, Clock clock) {
        this.repository = repository;
        this.mongo = mongo;
        this.store = store;
        this.sanitizer = sanitizer;
        this.imgproxy = imgproxy;
        this.fetcher = fetcher;
        this.props = props;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ upload

    public UploadTicket createUpload(CreateUploadRequest request, JwtPrincipal caller) {
        if (request.purpose().sellersOnly() && !caller.hasRole("ROLE_SELLER") && !caller.isAdmin()) {
            throw ApiException.forbidden("Only sellers can upload listing photos");
        }
        String contentType = ImageSanitizer.Format.ofMimeType(request.contentType())
                .orElseThrow(() -> ApiException.badRequest("Only JPEG, PNG and WebP images are accepted"))
                .mimeType;
        if (request.sizeBytes() > props.maxUploadBytes()) {
            throw ApiException.badRequest("Images can be at most " + props.maxUploadBytes() / (1024 * 1024) + " MB");
        }
        if (repository.countByOwnerIdAndStatus(caller.userId(), EMediaStatus.PENDING) >= props.maxPendingPerUser()) {
            throw ApiException.conflict("Too many unfinished uploads; confirm or wait for them to expire");
        }
        Instant now = clock.instant();
        Media media = repository.save(Media.pending(caller.userId(), request.purpose(), contentType,
                request.sizeBytes(), now, now.plus(props.pendingTtl())));
        ObjectStore.PresignedUpload put = store.presignPut(MediaKeys.incoming(media.getId()), contentType,
                request.sizeBytes(), props.uploadUrlTtl());
        return new UploadTicket(media.getId(), put.url(), "PUT", Map.of("Content-Type", put.contentType()),
                now.plus(props.uploadUrlTtl()), media.getUploadExpiresAt());
    }

    /**
     * Validates what was uploaded and makes it READY. Idempotent for READY media; a rejected upload is deleted and
     * answered with 422 and the reason.
     */
    public MediaResponse confirm(String id, JwtPrincipal caller) {
        Media media = load(id);
        if (!media.isOwnedBy(caller.userId())) {
            throw ApiException.forbidden("This upload belongs to someone else");
        }
        switch (media.getStatus()) {
            case READY -> { return toResponse(media); }
            case PENDING -> { }
            default -> throw ApiException.conflict("This upload is " + media.getStatus().name().toLowerCase());
        }
        if (clock.instant().isAfter(media.getUploadExpiresAt())) {
            throw ApiException.conflict("This upload has expired; start a new one");
        }
        String incoming = MediaKeys.incoming(id);
        long size = store.size(incoming).orElseThrow(() -> ApiException.conflict("Nothing has been uploaded yet"));
        if (size > props.maxUploadBytes()) {
            return reject(media, "The file is larger than " + props.maxUploadBytes() / (1024 * 1024) + " MB");
        }
        SanitizedImage clean;
        try {
            byte[] bytes = store.read(incoming, props.maxUploadBytes());
            if (bytes.length > props.maxUploadBytes()) {
                return reject(media, "The file is larger than " + props.maxUploadBytes() / (1024 * 1024) + " MB");
            }
            clean = sanitizer.sanitize(bytes, media.getDeclaredContentType());
        } catch (RejectedImageException e) {
            return reject(media, e.getMessage());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read upload " + id, e);
        }

        String key = MediaKeys.stored(id, clean.extension());
        store.write(key, clean.bytes(), clean.contentType());
        Media ready = mongo.findAndModify(
                Query.query(where("_id").is(id).and("status").is(EMediaStatus.PENDING)),
                MediaAnalyzer.queueIfAnalysed(new Update().set("status", EMediaStatus.READY).set("objectKey", key)
                        .set("contentType", clean.contentType()).set("sizeBytes", (long) clean.bytes().length)
                        .set("width", clean.width()).set("height", clean.height()).set("sha256", sha256(clean.bytes()))
                        .set("readyAt", clock.instant()).set("outboxPending", true), media.getPurpose(), clock.instant()),
                FindAndModifyOptions.options().returnNew(true), Media.class);
        store.delete(incoming);
        if (ready == null) {
            // Lost a race (a parallel confirm won, or it expired/was deleted meanwhile): report what is there now.
            Media now = load(id);
            if (now.getStatus() != EMediaStatus.READY) {
                store.delete(key);
                throw ApiException.conflict("This upload is " + now.getStatus().name().toLowerCase());
            }
            return toResponse(now);
        }
        log.info("Media {} ready: {} {}x{}, {} bytes (uploaded {})", id, ready.getContentType(), ready.getWidth(),
                ready.getHeight(), ready.getSizeBytes(), size);
        return toResponse(ready);
    }

    private MediaResponse reject(Media media, String reason) {
        mongo.updateFirst(Query.query(where("_id").is(media.getId()).and("status").is(EMediaStatus.PENDING)),
                new Update().set("status", EMediaStatus.REJECTED).set("rejectionReason", reason), Media.class);
        store.delete(MediaKeys.incoming(media.getId()));
        log.info("Media {} rejected: {}", media.getId(), reason);
        throw new ApiException(UNPROCESSABLE, reason);
    }

    // ------------------------------------------------------------------ read / delete

    /**
     * Ready media for public purposes (listing, review, avatar photos) is visible to anyone; everything else only
     * to its owner and admins. Others get 404, so ids of private uploads reveal nothing.
     */
    public MediaResponse get(String id, JwtPrincipal caller) {
        Media media = load(id);
        boolean privileged = caller != null && (media.isOwnedBy(caller.userId()) || caller.isAdmin());
        boolean publicItem = media.getStatus() == EMediaStatus.READY && media.getPurpose().publiclyVisible();
        if (!privileged && !publicItem) {
            throw ApiException.notFound("Media not found");
        }
        return toResponse(media);
    }

    public void delete(String id, JwtPrincipal caller) {
        Media media = load(id);
        if (!media.isOwnedBy(caller.userId()) && !caller.isAdmin()) {
            throw ApiException.forbidden("This media belongs to someone else");
        }
        if (media.getStatus().isGone()) {
            return;
        }
        if (media.getAttachedTo() != null) {
            throw ApiException.conflict("This photo is in use; remove it from where it is shown first");
        }
        Media deleted = mongo.findAndModify(
                Query.query(where("_id").is(id).and("status").is(media.getStatus()).and("attachedTo").isNull()),
                new Update().set("status", EMediaStatus.DELETED).set("outboxPending", false), Media.class);
        if (deleted == null) {
            delete(id, caller); // changed under us; re-evaluate
            return;
        }
        store.delete(MediaKeys.incoming(id));
        store.delete(media.getObjectKey());
    }

    // ------------------------------------------------------------------ other services

    /**
     * Attaches media to {@code attachedTo} for another service (PLAN.md 7.2). All or nothing, checked before
     * anything is marked: 404 unknown/deleted, 403 someone else's (IDOR), 400 uploaded for another purpose,
     * 409 not ready or already used elsewhere. Attaching again to the same target is a no-op.
     */
    public List<MediaRef> attach(AttachRequest request) {
        if (request.purpose() == EMediaPurpose.LOOKUP) {
            throw ApiException.badRequest("Lookup photos are only for searching and can't be attached");
        }
        if (request.ids().stream().distinct().count() != request.ids().size()) {
            throw ApiException.badRequest("The same photo is listed twice");
        }
        List<Media> items = new ArrayList<>();
        for (String id : request.ids()) {
            Media media = repository.findById(id).filter(m -> !m.getStatus().isGone())
                    .orElseThrow(() -> ApiException.notFound("Photo " + id + " not found"));
            if (!media.isOwnedBy(request.ownerId())) {
                throw ApiException.forbidden("Photo " + id + " belongs to someone else");
            }
            if (media.getPurpose() != request.purpose()) {
                throw ApiException.badRequest("Photo " + id + " was uploaded for " + media.getPurpose()
                        + ", not " + request.purpose());
            }
            if (media.getStatus() != EMediaStatus.READY) {
                throw ApiException.conflict("Photo " + id + " is " + media.getStatus().name().toLowerCase());
            }
            if (media.getAttachedTo() != null && !media.getAttachedTo().equals(request.attachedTo())) {
                throw ApiException.conflict("Photo " + id + " is already used elsewhere");
            }
            items.add(media);
        }
        List<MediaRef> refs = new ArrayList<>();
        for (Media media : items) {
            Media marked = mongo.findAndModify(
                    Query.query(where("_id").is(media.getId()).and("status").is(EMediaStatus.READY)
                            .orOperator(where("attachedTo").isNull(), where("attachedTo").is(request.attachedTo()))),
                    new Update().set("attachedTo", request.attachedTo()),
                    FindAndModifyOptions.options().returnNew(true), Media.class);
            if (marked == null) {
                throw ApiException.conflict("Photo " + media.getId() + " changed meanwhile; try again");
            }
            refs.add(toRef(marked));
        }
        return refs;
    }

    /**
     * Releases media no longer used by {@code attachedTo} and, unless {@code delete: false}, deletes it; anything
     * attached elsewhere is left alone.
     */
    public void detach(DetachRequest request) {
        for (String id : request.ids()) {
            Update update = new Update().unset("attachedTo");
            if (request.deleteAfter()) {
                update.set("status", EMediaStatus.DELETED).set("outboxPending", false);
            }
            Media released = mongo.findAndModify(
                    Query.query(where("_id").is(id).and("attachedTo").is(request.attachedTo())), update, Media.class);
            if (released != null && request.deleteAfter()) {
                store.delete(released.getObjectKey());
                store.delete(MediaKeys.incoming(id));
            }
        }
    }

    /**
     * Migration only (PLAN.md 7.2): imports an image hosted elsewhere through {@link ImageFetcher} (allowlisted
     * hosts) and the same {@link ImageSanitizer} as uploads, and attaches it. Idempotent per source and target.
     */
    public MediaRef importFrom(ImportRequest request) {
        Media existing = mongo.findOne(Query.query(where("importedFrom").is(request.sourceUrl())
                .and("attachedTo").is(request.attachedTo()).and("status").is(EMediaStatus.READY)), Media.class);
        if (existing != null) {
            return toRef(existing);
        }
        byte[] bytes = fetcher.fetch(request.sourceUrl());
        String type = ImageSanitizer.Format.sniffed(bytes)
                .orElseThrow(() -> new ApiException(UNPROCESSABLE, "The source is not a JPEG, PNG or WebP image"));
        SanitizedImage clean;
        try {
            clean = sanitizer.sanitize(bytes, type);
        } catch (RejectedImageException e) {
            throw new ApiException(UNPROCESSABLE, e.getMessage());
        }
        Instant now = clock.instant();
        Media media = Media.pending(request.ownerId(), request.purpose(), type, bytes.length, now, now);
        media.setImportedFrom(request.sourceUrl());
        media = repository.save(media);
        String key = MediaKeys.stored(media.getId(), clean.extension());
        store.write(key, clean.bytes(), clean.contentType());
        Media ready = mongo.findAndModify(Query.query(where("_id").is(media.getId())),
                MediaAnalyzer.queueIfAnalysed(new Update().set("status", EMediaStatus.READY).set("objectKey", key)
                        .set("contentType", clean.contentType()).set("sizeBytes", (long) clean.bytes().length)
                        .set("width", clean.width()).set("height", clean.height()).set("sha256", sha256(clean.bytes()))
                        .set("readyAt", now).set("outboxPending", true).set("attachedTo", request.attachedTo()),
                        request.purpose(), now),
                FindAndModifyOptions.options().returnNew(true), Media.class);
        log.info("Imported {} as media {} for {}", request.sourceUrl(), ready.getId(), request.attachedTo());
        return toRef(ready);
    }

    MediaRef toRef(Media m) {
        return new MediaRef(m.getId(), m.getPurpose().name(), m.getContentType(), m.getWidth(), m.getHeight(),
                imgproxy.forObject(m.getObjectKey()));
    }

    // ------------------------------------------------------------------ housekeeping

    /** Deletes uploads that were never confirmed within {@code media.pending-ttl} (1 h). */
    @Scheduled(fixedDelayString = "${media.expiry-sweep-ms:300000}", initialDelayString = "${media.expiry-sweep-ms:300000}")
    public int expireStaleUploads() {
        int expired = 0;
        List<Media> stale = mongo.find(Query.query(where("status").is(EMediaStatus.PENDING)
                .and("uploadExpiresAt").lt(clock.instant())).limit(500), Media.class);
        for (Media media : stale) {
            Media gone = mongo.findAndModify(
                    Query.query(where("_id").is(media.getId()).and("status").is(EMediaStatus.PENDING)),
                    new Update().set("status", EMediaStatus.EXPIRED), Media.class);
            if (gone != null) {
                store.delete(MediaKeys.incoming(media.getId()));
                expired++;
            }
        }
        // lookup photos (PLAN.md 7.3) are only for one search: gone after the same hour
        List<Media> lookups = mongo.find(Query.query(where("status").is(EMediaStatus.READY)
                .and("purpose").is(EMediaPurpose.LOOKUP).and("readyAt").lt(clock.instant().minus(props.pendingTtl())))
                .limit(500), Media.class);
        for (Media media : lookups) {
            Media gone = mongo.findAndModify(Query.query(where("_id").is(media.getId()).and("status").is(EMediaStatus.READY)),
                    new Update().set("status", EMediaStatus.DELETED).set("outboxPending", false).unset("analysisPending"),
                    Media.class);
            if (gone != null) {
                store.delete(media.getObjectKey());
                expired++;
            }
        }
        if (expired > 0) {
            log.info("Expired {} unconfirmed upload(s) and lookup photo(s)", expired);
        }
        return expired;
    }

    // ------------------------------------------------------------------ helpers

    private Media load(String id) {
        return repository.findById(id).orElseThrow(() -> ApiException.notFound("Media not found"));
    }

    MediaResponse toResponse(Media m) {
        boolean ready = m.getStatus() == EMediaStatus.READY;
        return new MediaResponse(m.getId(), m.getOwnerId(), m.getPurpose().name(), m.getStatus().name(),
                ready ? m.getContentType() : m.getDeclaredContentType(),
                ready ? m.getSizeBytes() : m.getDeclaredSizeBytes(),
                ready ? m.getWidth() : null, ready ? m.getHeight() : null,
                m.getRejectionReason(), m.getCreatedAt(),
                ready ? imgproxy.forObject(m.getObjectKey()) : null);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
