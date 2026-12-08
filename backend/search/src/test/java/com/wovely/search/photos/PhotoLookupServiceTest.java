package com.wovely.search.photos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.error.ApiException;
import com.wovely.common.media.MediaFeatures;
import com.wovely.search.config.PhotoProperties;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.OpenSearchHttp;

/** PLAN.md 7.3: which query runs, how scores become similarity, and that only the caller's listings come back. */
class PhotoLookupServiceTest {

    private final OpenSearchHttp os = mock(OpenSearchHttp.class);
    private final MediaFeaturesClient media = mock(MediaFeaturesClient.class);
    private final IndexManager listings = mock(IndexManager.class);
    private final PhotoLookupService service = new PhotoLookupService(os, media,
            new PhotoProperties("wovely-photos", "http://media", 2, 12, 5), listings);

    private static JsonNode json(Object o) {
        return OpenSearchHttp.JSON.valueToTree(o);
    }

    private static Map<String, Object> hit(String productId, double score) {
        return Map.of("_score", score, "_source", Map.of("productId", productId));
    }

    private static Map<String, Object> doc(String id, String seller) {
        return Map.of("_id", id, "found", true, "_source", Map.of("name", "Listing " + id, "sellerId", seller,
                "priceCents", 4_250, "stockQuantity", 3, "status", "APPROVED", "cover", Map.of("alt", "A basket")));
    }

    @Test
    void anEmbeddingRunsAFilteredKnnAndReportsCosineSimilarityPerListing() {
        when(listings.alias()).thenReturn("wovely-listings");
        when(media.analyze("m-q", "seller-1")).thenReturn(new MediaFeatures("m-q", "seller-1", "LOOKUP", null, 7L,
                List.of(0.6f, 0.8f), "clip"));
        when(os.post(eq("/wovely-photos/_search"), any())).thenReturn(json(Map.of("hits", Map.of("hits", List.of(
                hit("p-1", 0.98), hit("p-1", 0.9), hit("p-2", 0.6))))));
        when(os.post(eq("/wovely-listings/_mget"), any())).thenReturn(json(Map.of("docs", List.of(
                doc("p-1", "seller-1"), doc("p-2", "seller-1")))));

        PhotoLookupService.Result r = service.lookup("m-q", "seller-1");

        assertThat(r.method()).isEqualTo(PhotoLookupService.Method.EMBEDDING);
        assertThat(r.matches()).extracting(PhotoLookupService.Match::productId).containsExactly("p-1", "p-2");
        assertThat(r.matches().get(0).similarity()).isEqualTo(0.96); // 2 × 0.98 − 1
        assertThat(r.matches().get(0).priceCents()).isEqualTo(4_250);
        assertThat(r.matches().get(0).stockQuantity()).isEqualTo(3);

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(os).post(eq("/wovely-photos/_search"), body.capture());
        String q = json(body.getValue()).toString();
        assertThat(q).contains("\"knn\"").contains("\"sellerId\":\"seller-1\"").contains("\"forLookup\":true")
            .contains("\"embeddingModel\":\"clip\"");
    }

    @Test
    void withoutAnEmbeddingThePhashScriptCutsAtTheDistanceLimit() {
        when(listings.alias()).thenReturn("wovely-listings");
        when(media.analyze("m-q", "seller-1")).thenReturn(new MediaFeatures("m-q", "seller-1", "LOOKUP", null, 7L, null, null));
        when(os.post(eq("/wovely-photos/_search"), any())).thenReturn(json(Map.of("hits", Map.of("hits", List.of(hit("p-1", 62))))));
        when(os.post(eq("/wovely-listings/_mget"), any())).thenReturn(json(Map.of("docs", List.of(doc("p-1", "seller-1")))));

        PhotoLookupService.Result r = service.lookup("m-q", "seller-1");

        assertThat(r.method()).isEqualTo(PhotoLookupService.Method.PHASH);
        assertThat(r.matches().get(0).similarity()).isEqualTo(0.97); // 62 / 64
        JsonNode q = json(service.phashQuery(7L, "seller-1"));
        assertThat(q.path("min_score").asInt()).isEqualTo(52);
        assertThat(q.at("/query/script_score/script/params/h").asLong()).isEqualTo(7L);
    }

    @Test
    void aListingThatIsNotTheCallersIsDroppedEvenIfTheIndexSaidSo() {
        when(listings.alias()).thenReturn("wovely-listings");
        when(media.analyze("m-q", "seller-1")).thenReturn(new MediaFeatures("m-q", "seller-1", "LOOKUP", null, 7L,
                List.of(0.6f, 0.8f), "clip"));
        when(os.post(eq("/wovely-photos/_search"), any())).thenReturn(json(Map.of("hits", Map.of("hits", List.of(hit("p-9", 0.99))))));
        when(os.post(eq("/wovely-listings/_mget"), any())).thenReturn(json(Map.of("docs", List.of(doc("p-9", "seller-2")))));
        assertThat(service.lookup("m-q", "seller-1").matches()).isEmpty();
    }

    @Test
    void anEmbeddingOfAnotherSizeFallsBackToPhashAndNoFeaturesMeansNoMatches() {
        when(media.analyze("m-q", "seller-1")).thenReturn(new MediaFeatures("m-q", "seller-1", "LOOKUP", null, null,
                List.of(0.1f, 0.2f, 0.3f), "other-model"));
        PhotoLookupService.Result r = service.lookup("m-q", "seller-1");
        assertThat(r.method()).isEqualTo(PhotoLookupService.Method.NONE);
        assertThat(r.matches()).isEmpty();
        verify(os, never()).post(any(), any());
    }

    @Test
    void mediasRefusalIsPassedOn() {
        when(media.analyze("m-q", "seller-2")).thenThrow(ApiException.forbidden("This photo belongs to someone else"));
        assertThatThrownBy(() -> service.lookup("m-q", "seller-2")).isInstanceOf(ApiException.class)
            .hasMessage("This photo belongs to someone else");
    }
}
