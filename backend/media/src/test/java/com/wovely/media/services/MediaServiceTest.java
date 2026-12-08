package com.wovely.media.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;

import com.wovely.common.error.ApiException;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.media.models.EMediaPurpose;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;
import com.wovely.media.payload.CreateUploadRequest;
import com.wovely.media.payload.AttachRequest;
import com.wovely.media.payload.DetachRequest;
import com.wovely.media.payload.ImportRequest;
import com.wovely.media.repository.MediaRepository;
import com.wovely.media.services.ImageSanitizer.RejectedImageException;
import com.wovely.media.services.ImageSanitizer.SanitizedImage;
import com.wovely.media.storage.ObjectStore;
import com.wovely.media.support.TestProps;

/** PLAN.md 8.1 — upload rules, ownership and the confirm pipeline. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MediaServiceTest {

    static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    static final JwtPrincipal BUYER = new JwtPrincipal("buyer-1", "mara", List.of("ROLE_USER"));
    static final JwtPrincipal OTHER = new JwtPrincipal("buyer-2", "dan", List.of("ROLE_USER"));
    static final JwtPrincipal SELLER = new JwtPrincipal("seller-1", "ana", List.of("ROLE_SELLER"));
    static final JwtPrincipal ADMIN = new JwtPrincipal("admin-1", "admin", List.of("ROLE_ADMIN"));

    @Mock MediaRepository repository;
    @Mock MongoTemplate mongo;
    @Mock ObjectStore store;
    @Mock ImageSanitizer sanitizer;
    @Mock ImageFetcher fetcher;
    MediaService service;

    @BeforeEach
    void setUp() {
        service = new MediaService(repository, mongo, store, sanitizer, new ImgproxyUrls(TestProps.props()), fetcher,
                TestProps.props(), Clock.fixed(NOW, ZoneOffset.UTC));
        when(repository.save(any(Media.class))).thenAnswer(inv -> {
            Media m = inv.getArgument(0);
            m.setId("m-1");
            return m;
        });
        when(store.presignPut(anyString(), anyString(), anyLong(), any()))
            .thenAnswer(inv -> new ObjectStore.PresignedUpload("http://localhost:4200/wovely-media/" + inv.getArgument(0)
                    + "?X-Amz-Signature=x", inv.getArgument(1)));
    }

    private static Media pending(String owner, EMediaPurpose purpose) {
        Media m = Media.pending(owner, purpose, "image/jpeg", 5000, NOW.minusSeconds(60), NOW.plusSeconds(3540));
        m.setId("m-1");
        return m;
    }

    private static Media ready(String owner, EMediaPurpose purpose) {
        Media m = pending(owner, purpose);
        m.setStatus(EMediaStatus.READY);
        m.setObjectKey("media/m-1.jpg");
        m.setContentType("image/jpeg");
        m.setWidth(480);
        m.setHeight(640);
        return m;
    }

    private void stored(Media m) {
        when(repository.findById(m.getId())).thenReturn(Optional.of(m));
    }

    private static void assertStatus(Throwable e, HttpStatus status) {
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).getStatus()).isEqualTo(status);
    }

    // ------------------------------------------------------------------ create

    @Test
    void anUploadTicketBindsTypeAndSizeAndExpiresOnTime() {
        var ticket = service.createUpload(new CreateUploadRequest(EMediaPurpose.REVIEW, "IMAGE/JPEG", 5000L), BUYER);

        assertThat(ticket.id()).isEqualTo("m-1");
        assertThat(ticket.method()).isEqualTo("PUT");
        assertThat(ticket.headers()).containsEntry("Content-Type", "image/jpeg");
        assertThat(ticket.urlExpiresAt()).isEqualTo(NOW.plusSeconds(900));
        assertThat(ticket.confirmBy()).isEqualTo(NOW.plusSeconds(3600));
        verify(store).presignPut(eq("incoming/m-1"), eq("image/jpeg"), eq(5000L), eq(java.time.Duration.ofMinutes(15)));
        ArgumentCaptor<Media> saved = ArgumentCaptor.forClass(Media.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getOwnerId()).isEqualTo("buyer-1");
        assertThat(saved.getValue().getStatus()).isEqualTo(EMediaStatus.PENDING);
    }

    @Test
    void onlySellersAndAdminsMayUploadListingPhotos() {
        assertThatThrownBy(() -> service.createUpload(new CreateUploadRequest(EMediaPurpose.LISTING, "image/png", 10L), BUYER))
            .satisfies(e -> assertStatus(e, HttpStatus.FORBIDDEN));
        assertThat(service.createUpload(new CreateUploadRequest(EMediaPurpose.LISTING, "image/png", 10L), SELLER)).isNotNull();
        assertThat(service.createUpload(new CreateUploadRequest(EMediaPurpose.LISTING, "image/png", 10L), ADMIN)).isNotNull();
    }

    @Test
    void svgGifAndOtherTypesAreRefusedUpFront() {
        for (String type : List.of("image/svg+xml", "image/gif", "text/html", "application/octet-stream")) {
            assertThatThrownBy(() -> service.createUpload(new CreateUploadRequest(EMediaPurpose.AVATAR, type, 10L), BUYER))
                .satisfies(e -> assertStatus(e, HttpStatus.BAD_REQUEST));
        }
        verify(repository, never()).save(any());
    }

    @Test
    void filesOverEightMegabytesAreRefusedUpFront() {
        assertThatThrownBy(() -> service.createUpload(
                new CreateUploadRequest(EMediaPurpose.AVATAR, "image/jpeg", TestProps.MAX_BYTES + 1), BUYER))
            .satisfies(e -> assertStatus(e, HttpStatus.BAD_REQUEST))
            .hasMessage("Images can be at most 8 MB");
    }

    @Test
    void aUserCannotHoardUnfinishedUploads() {
        when(repository.countByOwnerIdAndStatus("buyer-1", EMediaStatus.PENDING)).thenReturn(20L);
        assertThatThrownBy(() -> service.createUpload(new CreateUploadRequest(EMediaPurpose.AVATAR, "image/jpeg", 10L), BUYER))
            .satisfies(e -> assertStatus(e, HttpStatus.CONFLICT));
    }

    // ------------------------------------------------------------------ confirm

    @Test
    void confirmingStoresTheCleanCopyAndDropsTheUpload() throws Exception {
        stored(pending("buyer-1", EMediaPurpose.REVIEW));
        when(store.size("incoming/m-1")).thenReturn(Optional.of(5000L));
        when(store.read("incoming/m-1", TestProps.MAX_BYTES)).thenReturn(new byte[] { 1 });
        when(sanitizer.sanitize(any(), eq("image/jpeg")))
            .thenReturn(new SanitizedImage(new byte[] { 9, 9 }, "image/jpeg", "jpg", 480, 640));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Media.class)))
            .thenAnswer(inv -> ready("buyer-1", EMediaPurpose.REVIEW));

        var response = service.confirm("m-1", BUYER);

        assertThat(response.status()).isEqualTo("READY");
        assertThat(response.urls()).containsOnlyKeys("thumb", "card", "full");
        verify(store).write("media/m-1.jpg", new byte[] { 9, 9 }, "image/jpeg");
        verify(store).delete("incoming/m-1");
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), any(FindAndModifyOptions.class), eq(Media.class));
        assertThat(query.getValue().getQueryObject()).containsEntry("status", EMediaStatus.PENDING);
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsEntry("status", EMediaStatus.READY).containsEntry("outboxPending", true)
            .containsEntry("sha256", MediaService.sha256(new byte[] { 9, 9 }));
    }

    @Test
    void someoneElsesUploadCannotBeConfirmed() {
        stored(pending("buyer-1", EMediaPurpose.REVIEW));
        assertThatThrownBy(() -> service.confirm("m-1", OTHER)).satisfies(e -> assertStatus(e, HttpStatus.FORBIDDEN));
        verify(store, never()).size(any());
    }

    @Test
    void confirmingBeforeUploadingIsAConflict() {
        stored(pending("buyer-1", EMediaPurpose.REVIEW));
        when(store.size("incoming/m-1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirm("m-1", BUYER))
            .satisfies(e -> assertStatus(e, HttpStatus.CONFLICT)).hasMessage("Nothing has been uploaded yet");
    }

    @Test
    void anExpiredUploadCannotBeConfirmed() {
        Media late = Media.pending("buyer-1", EMediaPurpose.REVIEW, "image/jpeg", 10, NOW.minusSeconds(7200), NOW.minusSeconds(1));
        late.setId("m-1");
        stored(late);
        assertThatThrownBy(() -> service.confirm("m-1", BUYER)).satisfies(e -> assertStatus(e, HttpStatus.CONFLICT));
    }

    @Test
    void aRejectedImageIs422AndItsUploadIsDeleted() throws Exception {
        stored(pending("buyer-1", EMediaPurpose.REVIEW));
        when(store.size("incoming/m-1")).thenReturn(Optional.of(100L));
        when(store.read("incoming/m-1", TestProps.MAX_BYTES)).thenReturn(new byte[] { '<' });
        when(sanitizer.sanitize(any(), any())).thenThrow(new RejectedImageException("Only JPEG, PNG and WebP images are accepted"));

        assertThatThrownBy(() -> service.confirm("m-1", BUYER))
            .satisfies(e -> assertStatus(e, HttpStatus.UNPROCESSABLE_CONTENT))
            .hasMessage("Only JPEG, PNG and WebP images are accepted");
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).updateFirst(any(Query.class), update.capture(), eq(Media.class));
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsEntry("status", EMediaStatus.REJECTED);
        verify(store).delete("incoming/m-1");
        verify(store, never()).write(any(), any(), any());
    }

    @Test
    void anOversizedObjectIsRejectedWithoutBeingRead() throws Exception {
        stored(pending("buyer-1", EMediaPurpose.REVIEW));
        when(store.size("incoming/m-1")).thenReturn(Optional.of(TestProps.MAX_BYTES + 1));
        assertThatThrownBy(() -> service.confirm("m-1", BUYER)).satisfies(e -> assertStatus(e, HttpStatus.UNPROCESSABLE_CONTENT));
        verify(store, never()).read(any(), anyLong());
    }

    @Test
    void confirmingTwiceIsHarmless() {
        stored(ready("buyer-1", EMediaPurpose.REVIEW));
        assertThat(service.confirm("m-1", BUYER).status()).isEqualTo("READY");
        verify(store, never()).size(any());
    }

    @Test
    void rejectedOrDeletedUploadsCannotBeConfirmed() {
        Media m = pending("buyer-1", EMediaPurpose.REVIEW);
        m.setStatus(EMediaStatus.REJECTED);
        stored(m);
        assertThatThrownBy(() -> service.confirm("m-1", BUYER)).satisfies(e -> assertStatus(e, HttpStatus.CONFLICT));
    }

    // ------------------------------------------------------------------ read / delete

    @Test
    void readyListingPhotosArePublicButChatMediaIsNot() {
        stored(ready("seller-1", EMediaPurpose.LISTING));
        assertThat(service.get("m-1", null).urls()).isNotEmpty();
        assertThat(service.get("m-1", OTHER).status()).isEqualTo("READY");

        stored(ready("buyer-1", EMediaPurpose.CHAT));
        assertThatThrownBy(() -> service.get("m-1", OTHER)).satisfies(e -> assertStatus(e, HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.get("m-1", null)).satisfies(e -> assertStatus(e, HttpStatus.NOT_FOUND));
        assertThat(service.get("m-1", BUYER).status()).isEqualTo("READY");
        assertThat(service.get("m-1", ADMIN).status()).isEqualTo("READY");
    }

    @Test
    void unfinishedUploadsAreOnlyVisibleToTheirOwner() {
        stored(pending("seller-1", EMediaPurpose.LISTING));
        assertThatThrownBy(() -> service.get("m-1", OTHER)).satisfies(e -> assertStatus(e, HttpStatus.NOT_FOUND));
        var own = service.get("m-1", SELLER);
        assertThat(own.status()).isEqualTo("PENDING");
        assertThat(own.urls()).isNull();
    }

    @Test
    void onlyTheOwnerOrAnAdminCanDelete() {
        stored(ready("buyer-1", EMediaPurpose.AVATAR));
        assertThatThrownBy(() -> service.delete("m-1", OTHER)).satisfies(e -> assertStatus(e, HttpStatus.FORBIDDEN));
        verify(store, never()).delete(any());

        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(ready("buyer-1", EMediaPurpose.AVATAR));
        service.delete("m-1", ADMIN);
        verify(store).delete("media/m-1.jpg");
        verify(store).delete("incoming/m-1");
    }

    // ------------------------------------------------------------------ attach / detach / import (PLAN.md 7.2)

    private static AttachRequest attach(String owner, EMediaPurpose purpose, String... ids) {
        return new AttachRequest(owner, purpose, List.of(ids), "listing:p-1");
    }

    private void markSucceeds() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Media.class)))
            .thenAnswer(inv -> {
                Media m = ready("seller-1", EMediaPurpose.LISTING);
                m.setAttachedTo("listing:p-1");
                return m;
            });
    }

    @Test
    void attachingOwnReadyMediaMarksItAndReturnsSignedUrls() {
        stored(ready("seller-1", EMediaPurpose.LISTING));
        markSucceeds();

        var refs = service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1"));

        assertThat(refs).singleElement().satisfies(r -> {
            assertThat(r.id()).isEqualTo("m-1");
            assertThat(r.width()).isEqualTo(480);
            assertThat(r.urls()).containsOnlyKeys("thumb", "card", "full");
            assertThat(r.urls().get("card")).startsWith("/img/");
        });
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(Media.class));
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsEntry("attachedTo", "listing:p-1");
    }

    @Test
    void attachingSomeoneElsesMediaIsForbiddenAndMarksNothing() {
        stored(ready("seller-2", EMediaPurpose.LISTING));
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.FORBIDDEN));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Media.class));
    }

    @Test
    void attachIsAllOrNothing() {
        stored(ready("seller-1", EMediaPurpose.LISTING));
        Media foreign = ready("seller-2", EMediaPurpose.LISTING);
        foreign.setId("m-2");
        when(repository.findById("m-2")).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1", "m-2")))
            .satisfies(e -> assertStatus(e, HttpStatus.FORBIDDEN));
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Media.class));
    }

    @Test
    void attachRefusesOtherPurposesUnfinishedMissingAndDuplicateMedia() {
        stored(ready("seller-1", EMediaPurpose.AVATAR));
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.BAD_REQUEST));
        stored(pending("seller-1", EMediaPurpose.LISTING));
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "nope")))
            .satisfies(e -> assertStatus(e, HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1", "m-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.BAD_REQUEST));
    }

    @Test
    void onePhotoCannotBeShownByTwoListings() {
        Media used = ready("seller-1", EMediaPurpose.LISTING);
        used.setAttachedTo("listing:other");
        stored(used);
        assertThatThrownBy(() -> service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.CONFLICT))
            .hasMessage("Photo m-1 is already used elsewhere");
    }

    @Test
    void attachingAgainToTheSameListingIsHarmless() {
        Media used = ready("seller-1", EMediaPurpose.LISTING);
        used.setAttachedTo("listing:p-1");
        stored(used);
        markSucceeds();
        assertThat(service.attach(attach("seller-1", EMediaPurpose.LISTING, "m-1"))).hasSize(1);
    }

    @Test
    void attachedMediaCannotBeDeletedByItsOwner() {
        Media used = ready("seller-1", EMediaPurpose.LISTING);
        used.setAttachedTo("listing:p-1");
        stored(used);
        assertThatThrownBy(() -> service.delete("m-1", SELLER)).satisfies(e -> assertStatus(e, HttpStatus.CONFLICT));
        verify(store, never()).delete(any());
    }

    @Test
    void detachingReleasesAndDeletesOnlyMediaOfThatTarget() {
        Media used = ready("seller-1", EMediaPurpose.LISTING);
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(used).thenReturn(null);

        service.detach(new DetachRequest(List.of("m-1", "m-2"), "listing:p-1", null));

        verify(store).delete("media/m-1.jpg");
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo, org.mockito.Mockito.times(2)).findAndModify(query.capture(), any(Update.class), eq(Media.class));
        assertThat(query.getAllValues().get(0).getQueryObject()).containsEntry("attachedTo", "listing:p-1");
    }

    @Test
    void detachingWithoutDeleteOnlyReleases() {
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(ready("seller-1", EMediaPurpose.LISTING));

        service.detach(new DetachRequest(List.of("m-1"), "listing:p-1", false));

        verify(store, never()).delete(any());
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), eq(Media.class));
        assertThat(update.getValue().getUpdateObject()).containsKey("$unset").doesNotContainKey("$set");
    }

    @Test
    void importingSanitizesAndAttaches() throws Exception {
        byte[] jpeg = com.wovely.media.support.TestImages.jpeg(200, 100);
        when(fetcher.fetch("https://images.unsplash.com/x")).thenReturn(jpeg);
        when(sanitizer.sanitize(jpeg, "image/jpeg")).thenReturn(new SanitizedImage(new byte[] { 7 }, "image/jpeg", "jpg", 200, 100));
        markSucceeds();

        var ref = service.importFrom(new ImportRequest("seller-1", EMediaPurpose.LISTING, "https://images.unsplash.com/x", "listing:p-1"));

        assertThat(ref.urls()).containsKey("card");
        verify(store).write("media/m-1.jpg", new byte[] { 7 }, "image/jpeg");
        ArgumentCaptor<Media> saved = ArgumentCaptor.forClass(Media.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getImportedFrom()).isEqualTo("https://images.unsplash.com/x");
    }

    @Test
    void importingTheSameSourceAgainReturnsTheFirstCopy() {
        Media done = ready("seller-1", EMediaPurpose.LISTING);
        when(mongo.findOne(any(Query.class), eq(Media.class))).thenReturn(done);

        assertThat(service.importFrom(new ImportRequest("seller-1", EMediaPurpose.LISTING, "https://images.unsplash.com/x", "listing:p-1")).id())
            .isEqualTo("m-1");
        verify(fetcher, never()).fetch(any());
    }

    @Test
    void anImportThatIsNotAnImageIs422() {
        when(fetcher.fetch(any())).thenReturn("<html>".getBytes());
        assertThatThrownBy(() -> service.importFrom(new ImportRequest("seller-1", EMediaPurpose.LISTING, "https://images.unsplash.com/x", "listing:p-1")))
            .satisfies(e -> assertStatus(e, HttpStatus.UNPROCESSABLE_CONTENT));
        verify(repository, never()).save(any());
    }

    // ------------------------------------------------------------------ expiry

    @Test
    void staleUploadsExpireAndTheirObjectsAreDeleted() {
        Media stale = pending("buyer-1", EMediaPurpose.REVIEW);
        when(mongo.find(any(Query.class), eq(Media.class))).thenAnswer(inv ->
                EMediaStatus.PENDING.equals(inv.getArgument(0, Query.class).getQueryObject().get("status"))
                        ? List.of(stale) : List.of());
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(stale);

        assertThat(service.expireStaleUploads()).isEqualTo(1);
        verify(store).delete("incoming/m-1");
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo, org.mockito.Mockito.times(2)).find(query.capture(), eq(Media.class));
        assertThat(query.getAllValues().get(0).getQueryObject()).containsEntry("status", EMediaStatus.PENDING)
            .containsEntry("uploadExpiresAt", new org.bson.Document("$lt", NOW));
    }

    @Test
    void lookupPhotosAreDeletedAfterAnHour() {
        Media lookup = pending("seller-1", EMediaPurpose.LOOKUP);
        lookup.setStatus(EMediaStatus.READY);
        lookup.setObjectKey("media/m-1.jpg");
        when(mongo.find(any(Query.class), eq(Media.class))).thenAnswer(inv ->
                EMediaStatus.READY.equals(inv.getArgument(0, Query.class).getQueryObject().get("status"))
                        ? List.of(lookup) : List.of());
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(lookup);

        assertThat(service.expireStaleUploads()).isEqualTo(1);
        verify(store).delete("media/m-1.jpg");
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(mongo, org.mockito.Mockito.times(2)).find(query.capture(), eq(Media.class));
        assertThat(query.getAllValues().get(1).getQueryObject()).containsEntry("purpose", EMediaPurpose.LOOKUP)
            .containsEntry("readyAt", new org.bson.Document("$lt", NOW.minus(java.time.Duration.ofHours(1))));
    }

    @Test
    void lookupPhotosCanNeverBeAttached() {
        assertThatThrownBy(() -> service.attach(new AttachRequest("seller-1", EMediaPurpose.LOOKUP, List.of("m-1"), "listing:p-1")))
            .isInstanceOf(ApiException.class).hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST);
    }

    @Test
    void anUploadConfirmedMeanwhileIsNotExpired() {
        when(mongo.find(any(Query.class), eq(Media.class))).thenReturn(List.of(pending("buyer-1", EMediaPurpose.REVIEW)));
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(Media.class))).thenReturn(null);

        assertThat(service.expireStaleUploads()).isZero();
        verify(store, never()).delete(any());
    }
}
