package com.wovely.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.events.MediaAnalyzed;
import com.wovely.common.events.ProductChanged;
import com.wovely.common.media.MediaFeatures;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.OpenSearchHttp;
import com.wovely.search.photos.PhotoIndex;
import com.wovely.search.services.ReindexService;
import com.wovely.search.support.AbstractSearchIT;
import com.wovely.search.support.TestTokens;

/**
 * PLAN.md 7.3 end to end in search: listing events + media features → photos index (real OpenSearch k-NN) →
 * {@code POST /api/search/photo-lookup}. Vectors are 8-dimensional here (search.photos.dimensions=8).
 */
class PhotoLookupIT extends AbstractSearchIT {

    @Autowired MockMvc mvc;
    @Autowired RabbitTemplate rabbit;
    @Autowired IndexManager indices;
    @Autowired PhotoIndex photos;
    @Autowired ReindexService reindex;

    static final String MODEL = "ViT-B-32/test";
    private String tag;

    @BeforeEach
    void ready() throws Exception {
        tag = UUID.randomUUID().toString().substring(0, 8);
        long deadline = System.currentTimeMillis() + 60_000;
        while (indices.liveIndex() == null || reindex.status().state() == ReindexService.State.RUNNING) {
            assertThat(System.currentTimeMillis()).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    /** A unit vector pointing mostly along axis {@code axis}, nudged by {@code nudge} along the next one. */
    static List<Float> vector(int axis, float nudge) {
        float[] v = new float[8];
        v[axis] = 1;
        v[(axis + 1) % 8] = nudge;
        double norm = Math.sqrt(1 + nudge * nudge);
        Float[] out = new Float[8];
        for (int i = 0; i < 8; i++) out[i] = (float) (v[i] / norm);
        return List.of(out);
    }

    private String photo(String owner, List<Float> embedding, Long phash, String attachedTo) {
        String id = "m-" + tag + "-" + UUID.randomUUID().toString().substring(0, 6);
        MEDIA.put(id, new MediaFeatures(id, owner, attachedTo == null ? "LOOKUP" : "LISTING", attachedTo, phash, embedding,
                embedding == null ? null : MODEL));
        return id;
    }

    private void listing(String id, String seller, long version, String status, List<String> photoIds) {
        rabbit.convertAndSend(ProductChanged.EXCHANGE, ProductChanged.ROUTING_KEY, new ProductChanged(id, seller, version,
                status, "Listing " + id, "", "Home", "Home", List.of(), "Sibiu", "Sibiu", null, null, "LOW", false, true,
                4_250, null, 0, 0, Instant.now(), Instant.now(), photoIds));
    }

    private JsonNode lookup(String token, String mediaId, int expectStatus) throws Exception {
        String body = mvc.perform(post("/api/search/photo-lookup").header("Authorization", TestTokens.bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"mediaId\":\"" + mediaId + "\"}"))
            .andExpect(status().is(expectStatus)).andReturn().getResponse().getContentAsString();
        return OpenSearchHttp.JSON.readTree(body);
    }

    private JsonNode awaitLookup(String token, String mediaId, java.util.function.Predicate<JsonNode> until) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            photos.refresh();
            indices.refresh();
            last = lookup(token, mediaId, 200);
            if (until.test(last)) return last;
            Thread.sleep(200);
        }
        throw new AssertionError("lookup never matched; last " + last);
    }

    private static List<String> ids(JsonNode r) {
        List<String> out = new java.util.ArrayList<>();
        r.path("matches").forEach(m -> out.add(m.path("productId").asText()));
        return out;
    }

    @Test
    void theSamePhotoFindsTheSellersOwnListingFirstAndNeverAnotherSellers() throws Exception {
        String seller = TestTokens.SELLER_ID;
        String basket = tag + "-basket", mug = tag + "-mug", theirs = tag + "-theirs";
        listing(basket, seller, 10, "APPROVED", List.of(photo(seller, vector(0, 0.05f), 1L, "listing:" + basket)));
        listing(mug, seller, 10, "PENDING", List.of(photo(seller, vector(3, 0f), 2L, "listing:" + mug)));
        // another seller's listing with the very same picture
        listing(theirs, TestTokens.OTHER_SELLER_ID, 10, "APPROVED",
                List.of(photo(TestTokens.OTHER_SELLER_ID, vector(0, 0f), 1L, "listing:" + theirs)));

        String query = photo(seller, vector(0, 0f), 1L, null);
        JsonNode r = awaitLookup(TestTokens.seller(), query, res -> ids(res).contains(mug));

        assertThat(r.path("method").asText()).isEqualTo("EMBEDDING");
        assertThat(ids(r)).startsWith(basket).doesNotContain(theirs);
        JsonNode first = r.path("matches").get(0);
        assertThat(first.path("similarity").asDouble()).isGreaterThan(0.99);
        assertThat(first.path("name").asText()).isEqualTo("Listing " + basket);
        assertThat(first.path("priceCents").asLong()).isEqualTo(4_250);
        assertThat(r.path("matches").get(1).path("similarity").asDouble()).isLessThan(0.1); // orthogonal
    }

    @Test
    void withoutAnEmbeddingThePhashFindsNearDuplicatesOnly() throws Exception {
        String seller = TestTokens.SELLER_ID;
        long hash = 0x0F0F_F0F0_1234_5678L;
        String same = tag + "-same", other = tag + "-other";
        listing(same, seller, 10, "APPROVED", List.of(photo(seller, null, hash ^ 0b111L, "listing:" + same))); // 3 bits off
        listing(other, seller, 10, "APPROVED", List.of(photo(seller, null, ~hash, "listing:" + other))); // 64 bits off

        String query = photo(seller, null, hash, null); // vision was down for the query photo
        JsonNode r = awaitLookup(TestTokens.seller(), query, res -> ids(res).contains(same));

        assertThat(r.path("method").asText()).isEqualTo("PHASH");
        assertThat(ids(r)).contains(same).doesNotContain(other);
        double sim = r.path("matches").get(ids(r).indexOf(same)).path("similarity").asDouble();
        assertThat(sim).isEqualTo(Math.round((61 / 64.0) * 100) / 100.0);
    }

    @Test
    void archivedListingsAndRemovedPhotosAreNotFoundAndLateEventsDontBringThemBack() throws Exception {
        // a seller of its own, so other tests' listings never fill the top matches
        String seller = "seller-" + tag;
        String token = TestTokens.token("maker-" + tag, seller, "ROLE_SELLER");
        String keep = tag + "-keep", gone = tag + "-gone";
        String kept = photo(seller, vector(5, 0f), 9L, "listing:" + keep);
        String removed = photo(seller, vector(2, 0f), 9L, "listing:" + keep);
        listing(keep, seller, 10, "APPROVED", List.of(kept, removed));
        listing(gone, seller, 10, "APPROVED", List.of(photo(seller, vector(5, 0.02f), 9L, "listing:" + gone)));
        String query = photo(seller, vector(5, 0f), 9L, null);
        String byRemovedPhoto = photo(seller, vector(2, 0f), 9L, null);
        awaitLookup(token, query, res -> ids(res).containsAll(List.of(keep, gone)));
        assertThat(lookup(token, byRemovedPhoto, 200).path("matches").get(0).path("similarity").asDouble()).isGreaterThan(0.99);

        listing(gone, seller, 20, "ARCHIVED", List.of());           // archived: switched off
        listing(keep, seller, 20, "APPROVED", List.of(kept));        // one photo removed from the listing
        listing(gone, seller, 15, "APPROVED", List.of());            // late, older event
        JsonNode r = awaitLookup(token, query, res -> !ids(res).contains(gone));
        assertThat(ids(r)).containsExactly(keep);
        // the removed photo no longer matches strongly: only the kept one (orthogonal) is left
        JsonNode viaRemoved = awaitLookup(token, byRemovedPhoto,
                res -> res.path("matches").size() > 0 && res.path("matches").get(0).path("similarity").asDouble() < 0.1);
        assertThat(ids(viaRemoved)).containsExactly(keep);
    }

    @Test
    void featuresThatArriveAfterTheListingAreAddedByMediaAnalyzed() throws Exception {
        String seller = TestTokens.SELLER_ID;
        String late = tag + "-late";
        String photoId = photo(seller, null, null, "listing:" + late); // not analysed yet when the listing is indexed
        listing(late, seller, 10, "APPROVED", List.of(photoId));
        String query = photo(seller, vector(6, 0f), 5L, null);
        Thread.sleep(1_000);
        assertThat(ids(lookup(TestTokens.seller(), query, 200))).doesNotContain(late);

        MEDIA.put(photoId, new MediaFeatures(photoId, seller, "LISTING", "listing:" + late, 5L, vector(6, 0f), MODEL));
        rabbit.convertAndSend(MediaAnalyzed.EXCHANGE, MediaAnalyzed.ROUTING_KEY,
                new MediaAnalyzed(photoId, seller, "listing:" + late, true, Instant.now()));
        JsonNode r = awaitLookup(TestTokens.seller(), query, res -> ids(res).contains(late));
        assertThat(r.path("matches").get(0).path("productId").asText()).isEqualTo(late);
    }

    @Test
    void onlyTheOwnerMaySearchWithAPhotoAndOnlySellersMaySearch() throws Exception {
        String query = photo(TestTokens.SELLER_ID, vector(1, 0f), 1L, null);
        JsonNode denied = lookup(TestTokens.otherSeller(), query, 403);
        assertThat(denied.path("message").asText()).isEqualTo("This photo belongs to someone else");
        lookup(TestTokens.seller(), "m-unknown-" + tag, 404);
        mvc.perform(post("/api/search/photo-lookup").header("Authorization", TestTokens.bearer(TestTokens.buyer()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"mediaId\":\"" + query + "\"}"))
            .andExpect(status().isForbidden());
    }

    @Test
    void aReindexRepairsThePhotosIndexToo() throws Exception {
        String seller = TestTokens.SELLER_ID;
        String lost = tag + "-lost";
        String photoId = photo(seller, vector(7, 0f), 3L, "listing:" + lost);
        // the event was lost; the catalog snapshot still has the listing
        SNAPSHOT.add(new com.wovely.search.index.ListingWriter.SnapshotItem(new ProductChanged(lost, seller, 30, "APPROVED",
                "Listing " + lost, "", "Home", "Home", List.of(), "Sibiu", "Sibiu", null, null, "LOW", false, true, 100,
                null, 0, 0, Instant.now(), Instant.now(), List.of(photoId)), 1, 1));
        try {
            mvc.perform(post("/internal/search/reindex").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isAccepted());
            long deadline = System.currentTimeMillis() + 30_000;
            while (reindex.status().state() == ReindexService.State.RUNNING && System.currentTimeMillis() < deadline) {
                Thread.sleep(100);
            }
            assertThat(reindex.status().state()).isEqualTo(ReindexService.State.DONE);
            JsonNode r = awaitLookup(TestTokens.seller(), photo(seller, vector(7, 0f), 3L, null), res -> ids(res).contains(lost));
            assertThat(r.path("matches").get(0).path("productId").asText()).isEqualTo(lost);
        } finally {
            SNAPSHOT.clear();
        }
    }

}
