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
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.bson.Document;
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
import com.wovely.common.media.MediaFeatures;
import com.wovely.media.config.AnalysisProperties;
import com.wovely.media.models.EMediaPurpose;
import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;
import com.wovely.media.storage.ObjectStore;
import com.wovely.media.support.TestImages;
import com.wovely.media.support.TestProps;

/** PLAN.md 7.3: what gets stored, when it is retried, and who may search with which photo. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MediaAnalyzerTest {

    static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    static final List<Float> VECTOR = List.of(0.6f, 0.8f);

    @Mock MongoTemplate mongo;
    @Mock ObjectStore store;
    @Mock VisionClient vision;

    MediaAnalyzer analyzer;

    @BeforeEach
    void setUp() throws Exception {
        analyzer = new MediaAnalyzer(mongo, store, vision,
                new AnalysisProperties("http://vision:8000", Duration.ofSeconds(5), 2000, 3, Duration.ofSeconds(30)),
                TestProps.props(), Clock.fixed(NOW, ZoneOffset.UTC));
        when(store.read(anyString(), anyLong())).thenReturn(TestImages.fixture("seed-basket.jpg"));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(Media.class)))
            .thenAnswer(inv -> new Media());
    }

    private static Media ready(EMediaPurpose purpose, String attachedTo, int attempts) {
        Media m = Media.pending("seller-1", purpose, "image/jpeg", 100, NOW, NOW);
        m.setId("m-1");
        m.setStatus(EMediaStatus.READY);
        m.setObjectKey("media/m-1.jpg");
        m.setContentType("image/jpeg");
        m.setAttachedTo(attachedTo);
        m.setAnalysisAttempts(attempts);
        return m;
    }

    private Document stored() {
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(any(Query.class), update.capture(), any(FindAndModifyOptions.class), eq(Media.class));
        return update.getValue().getUpdateObject();
    }

    private static Document set(Document update) {
        return update.get("$set", Document.class);
    }

    @Test
    void storesPhashAndEmbeddingAndTellsSearchAboutAnAttachedPhoto() {
        when(vision.embed(any(), eq("image/jpeg"))).thenReturn(Optional.of(new VisionClient.Embedding("ViT-B-32/x", 2, VECTOR)));

        analyzer.analyze(ready(EMediaPurpose.LISTING, "listing:p-1", 0));

        Document u = stored();
        assertThat(set(u)).containsKey("phash").containsEntry("embedding", VECTOR)
            .containsEntry("embeddingModel", "ViT-B-32/x").containsEntry("analyzedOutboxPending", true)
            .containsEntry("analysisAttempts", 1);
        assertThat(u.get("$unset", Document.class)).containsKeys("analysisPending", "nextAnalysisAt");
    }

    @Test
    void visionDownKeepsThePhashAndRetriesWithGrowingBackoff() {
        when(vision.embed(any(), any())).thenReturn(Optional.empty());

        analyzer.analyze(ready(EMediaPurpose.LISTING, null, 1));

        Document s = set(stored());
        assertThat(s).containsKey("phash").doesNotContainKey("embedding").doesNotContainKey("analyzedOutboxPending")
            .containsEntry("analysisPending", true).containsEntry("analysisAttempts", 2);
        assertThat(s.get("nextAnalysisAt")).isEqualTo(NOW.plusSeconds(60)); // 30 s × 2^(2-1)
    }

    @Test
    void afterTheLastAttemptThePhotoKeepsItsPhashOnly() {
        when(vision.embed(any(), any())).thenReturn(Optional.empty());
        analyzer.analyze(ready(EMediaPurpose.LISTING, "listing:p-1", 2));
        Document u = stored();
        assertThat(u.get("$unset", Document.class)).containsKey("analysisPending");
        assertThat(set(u)).containsEntry("analyzedOutboxPending", true); // search still gets the pHash
    }

    @Test
    void existingFeaturesAreNotRecomputed() throws Exception {
        Media m = ready(EMediaPurpose.LOOKUP, null, 0);
        m.setPhash(42L);
        when(vision.embed(any(), any())).thenReturn(Optional.of(new VisionClient.Embedding("ViT-B-32/x", 2, VECTOR)));
        analyzer.analyze(m);
        assertThat(set(stored())).doesNotContainKey("phash").containsKey("embedding");
    }

    @Test
    void searchingWithSomeoneElsesPhotoIsForbidden() {
        when(mongo.findById("m-1", Media.class)).thenReturn(ready(EMediaPurpose.LOOKUP, null, 0));
        assertThatThrownBy(() -> analyzer.analyzeFor("m-1", "seller-2")).isInstanceOf(ApiException.class)
            .hasFieldOrPropertyWithValue("status", HttpStatus.FORBIDDEN);
        verify(vision, never()).embed(any(), any());
    }

    @Test
    void onlyReadyListingOrLookupPhotosCanBeSearchedWith() {
        assertThatThrownBy(() -> analyzer.analyzeFor("missing", "seller-1"))
            .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND);

        Media review = ready(EMediaPurpose.REVIEW, null, 0);
        when(mongo.findById("m-1", Media.class)).thenReturn(review);
        assertThatThrownBy(() -> analyzer.analyzeFor("m-1", "seller-1"))
            .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST);

        Media pending = ready(EMediaPurpose.LOOKUP, null, 0);
        pending.setStatus(EMediaStatus.PENDING);
        when(mongo.findById("m-1", Media.class)).thenReturn(pending);
        assertThatThrownBy(() -> analyzer.analyzeFor("m-1", "seller-1"))
            .hasFieldOrPropertyWithValue("status", HttpStatus.CONFLICT);
    }

    @Test
    void anAnalysedLookupPhotoIsAnsweredWithoutCallingVisionAgain() {
        Media done = ready(EMediaPurpose.LOOKUP, null, 1);
        done.setPhash(7L);
        done.setEmbedding(VECTOR);
        done.setEmbeddingModel("ViT-B-32/x");
        when(mongo.findById("m-1", Media.class)).thenReturn(done);

        MediaFeatures f = analyzer.analyzeFor("m-1", "seller-1");

        assertThat(f.hasEmbedding()).isTrue();
        assertThat(f.phash()).isEqualTo(7L);
        assertThat(f.purpose()).isEqualTo("LOOKUP");
        verify(vision, never()).embed(any(), any());
    }

    @Test
    void onlyAnalysedPurposesAreQueuedOnConfirm() {
        assertThat(MediaAnalyzer.queueIfAnalysed(new Update(), EMediaPurpose.LISTING, NOW).getUpdateObject()
            .get("$set", Document.class)).containsEntry("analysisPending", true);
        assertThat(MediaAnalyzer.queueIfAnalysed(new Update(), EMediaPurpose.REVIEW, NOW).getUpdateObject()).isEmpty();
    }
}
