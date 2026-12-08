package com.wovely.media.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.common.media.MediaFeatures;
import com.wovely.media.config.AnalysisProperties;
import com.wovely.media.config.MediaProperties;
import com.wovely.media.models.EMediaPurpose;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;
import com.wovely.media.storage.ObjectStore;

/**
 * Similarity features of listing and lookup photos (PLAN.md 7.3, ADR 0008): a pHash, always computed here, and a
 * CLIP embedding from the vision sidecar when it answers.
 *
 * <ul>
 *   <li>Confirm marks analysable photos {@code analysisPending}; {@link #analyzePending} works through them in the
 *       background, so uploads don't wait for inference.</li>
 *   <li>Vision down: the pHash is stored at once and the embedding is retried with exponential back-off, up to
 *       {@code maxAttempts}; after that the photo keeps its pHash only.</li>
 *   <li>A photo attached to a listing gets {@code analyzedOutboxPending} in the same update, so search hears about
 *       it ({@code MediaAnalyzed}).</li>
 *   <li>Start-up backfill: ready listing photos from before 7.3 are queued once.</li>
 * </ul>
 */
@Service
public class MediaAnalyzer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MediaAnalyzer.class);
    static final int BATCH = 20;

    private final MongoTemplate mongo;
    private final ObjectStore store;
    private final VisionClient vision;
    private final AnalysisProperties props;
    private final MediaProperties mediaProps;
    private final Clock clock;

    public MediaAnalyzer(MongoTemplate mongo, ObjectStore store, VisionClient vision, AnalysisProperties props,
            MediaProperties mediaProps, Clock clock) {
        this.mongo = mongo;
        this.store = store;
        this.vision = vision;
        this.props = props;
        this.mediaProps = mediaProps;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${media.analysis.poll-ms:2000}")
    public int analyzePending() {
        List<Media> due = mongo.find(Query.query(where("analysisPending").is(true).and("status").is(EMediaStatus.READY)
                .and("nextAnalysisAt").lte(clock.instant())).with(Sort.by("nextAnalysisAt")).limit(BATCH), Media.class);
        int done = 0;
        for (Media media : due) {
            try {
                analyze(media);
                done++;
            } catch (RuntimeException e) {
                log.warn("Analysis of {} failed: {}", media.getId(), e.getMessage());
            }
        }
        return done;
    }

    /**
     * A seller's lookup (or own listing) photo, analysed now if needed (PLAN.md 7.3). 404 unknown, 403 someone
     * else's, 409 not ready, 400 a purpose that is never analysed.
     */
    public MediaFeatures analyzeFor(String id, String ownerId) {
        Media media = mongo.findById(id, Media.class);
        if (media == null || media.getStatus().isGone()) {
            throw ApiException.notFound("Photo not found");
        }
        if (!media.isOwnedBy(ownerId)) {
            throw ApiException.forbidden("This photo belongs to someone else");
        }
        if (media.getStatus() != EMediaStatus.READY) {
            throw ApiException.conflict("This photo is " + media.getStatus().name().toLowerCase());
        }
        if (!media.getPurpose().analysed()) {
            throw ApiException.badRequest("Only listing and lookup photos can be searched with");
        }
        Media analysed = media.getPhash() == null || media.getEmbedding() == null ? analyze(media) : media;
        return features(analysed);
    }

    /** Features of ready media, for search; unknown or gone ids are left out. */
    public List<MediaFeatures> features(List<String> ids) {
        return mongo.find(Query.query(where("_id").in(ids).and("status").is(EMediaStatus.READY)), Media.class)
                .stream().map(MediaAnalyzer::features).toList();
    }

    /** Computes what is missing and stores it with one guarded update; returns the stored state. */
    Media analyze(Media media) {
        byte[] bytes;
        try {
            bytes = store.read(media.getObjectKey(), mediaProps.maxUploadBytes());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + media.getObjectKey(), e);
        }
        Instant now = clock.instant();
        Update update = new Update();
        Long phash = media.getPhash();
        if (phash == null) {
            try {
                phash = PerceptualHash.of(bytes);
                update.set("phash", phash);
            } catch (IOException e) {
                log.warn("No pHash for {}: {}", media.getId(), e.getMessage());
            }
        }
        boolean hasEmbedding = media.getEmbedding() != null;
        if (!hasEmbedding) {
            Optional<VisionClient.Embedding> e = vision.embed(bytes, media.getContentType());
            if (e.isPresent()) {
                update.set("embedding", e.get().embedding()).set("embeddingModel", e.get().model());
                hasEmbedding = true;
            }
        }
        int attempts = media.getAnalysisAttempts() + 1;
        if (hasEmbedding || attempts >= props.maxAttempts()) {
            update.unset("analysisPending").unset("nextAnalysisAt");
        } else {
            long factor = 1L << Math.min(attempts - 1, 6);
            update.set("analysisPending", true).set("nextAnalysisAt", now.plus(props.retryBackoff().multipliedBy(factor)));
        }
        update.set("analysisAttempts", attempts);
        if (media.getAttachedTo() != null && (phash != null || hasEmbedding)) {
            update.set("analyzedOutboxPending", true);
        }
        Media stored = mongo.findAndModify(Query.query(where("_id").is(media.getId()).and("status").is(EMediaStatus.READY)),
                update, FindAndModifyOptions.options().returnNew(true), Media.class);
        if (stored == null) {
            throw ApiException.conflict("This photo changed meanwhile");
        }
        log.debug("Analysed {}: pHash {}, embedding {} (attempt {})", media.getId(), phash != null, hasEmbedding, attempts);
        return stored;
    }

    @Override
    public void run(ApplicationArguments args) {
        long queued = backfill();
        if (queued > 0) {
            log.info("Queued {} listing photo(s) for analysis (PLAN.md 7.3)", queued);
        }
    }

    /** Ready listing photos without a pHash and not queued yet; idempotent. */
    public long backfill() {
        return mongo.updateMulti(Query.query(where("status").is(EMediaStatus.READY).and("purpose").is(EMediaPurpose.LISTING)
                .and("phash").exists(false).and("analysisPending").exists(false).and("analysisAttempts").exists(false)),
                new Update().set("analysisPending", true).set("nextAnalysisAt", clock.instant()), Media.class)
                .getModifiedCount();
    }

    /** Update for a photo that just became READY: analysable ones are queued right away. */
    public static Update queueIfAnalysed(Update update, EMediaPurpose purpose, Instant now) {
        return purpose.analysed() ? update.set("analysisPending", true).set("nextAnalysisAt", now) : update;
    }

    static MediaFeatures features(Media m) {
        return new MediaFeatures(m.getId(), m.getOwnerId(), m.getPurpose().name(), m.getAttachedTo(), m.getPhash(),
                m.getEmbedding(), m.getEmbeddingModel());
    }
}
