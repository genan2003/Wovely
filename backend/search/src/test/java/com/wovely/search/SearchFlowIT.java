package com.wovely.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.ListingWriter;
import com.wovely.search.index.OpenSearchHttp;
import com.wovely.search.services.ReindexService;
import com.wovely.search.support.AbstractSearchIT;
import com.wovely.search.support.TestTokens;

/**
 * PLAN.md 8.2 end to end: events on RabbitMQ → OpenSearch index → {@code GET /api/search}. Every test uses its own
 * marker word in the listing names, so results from other tests never interfere.
 */
class SearchFlowIT extends AbstractSearchIT {

    @Autowired MockMvc mvc;
    @Autowired RabbitTemplate rabbit;
    @Autowired IndexManager indices;
    @Autowired ReindexService reindex;

    private String tag;

    @BeforeEach
    void awaitFirstIndex() throws Exception {
        tag = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        long deadline = System.currentTimeMillis() + 60_000;
        while (indices.liveIndex() == null || reindex.status().state() == ReindexService.State.RUNNING) {
            assertThat(System.currentTimeMillis()).as("first index ready").isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    // ------------------------------------------------------------------ helpers

    private ProductChanged listing(String id, long version, String status, String name, String category,
            List<String> materials, String emission, double lat, double lon, long cents) {
        return new ProductChanged(id, "seller-1", version, status, name + " " + tag, "Lucrat manual din lana",
                category, category + " > All", materials, "Sibiu", "Sibiu", lat, lon, emission, true, true, cents,
                new ProductChanged.Cover("m-" + id, "Photo of " + name, 800, 600, Map.of("card", "/img/" + id)),
                4.0, 1, Instant.now(), Instant.now());
    }

    private ProductChanged listing(String id, long version, String name) {
        return listing(id, version, "APPROVED", name, "Clothing", List.of("wool"), "ZERO", 45.79, 24.15, 10_000);
    }

    private void send(ProductChanged e) {
        rabbit.convertAndSend(ProductChanged.EXCHANGE, ProductChanged.ROUTING_KEY, e);
    }

    private void send(StockChanged e) {
        rabbit.convertAndSend(StockChanged.EXCHANGE, StockChanged.ROUTING_KEY, e);
    }

    private JsonNode search(String... params) throws Exception {
        var req = get("/api/search").param("q", tag);
        for (int i = 0; i < params.length; i += 2) {
            req = req.param(params[i], params[i + 1]);
        }
        String body = mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return OpenSearchHttp.JSON.readTree(body);
    }

    /** Searches until {@code until} holds (events are asynchronous, the index refreshes every second). */
    private JsonNode await(Predicate<JsonNode> until, String... params) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            indices.refresh();
            last = search(params);
            if (until.test(last)) {
                return last;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("condition not met; last result " + last);
    }

    private static List<String> ids(JsonNode result) {
        List<String> ids = new java.util.ArrayList<>();
        result.path("items").forEach(i -> ids.add(i.path("id").asText()));
        return ids;
    }

    private static Predicate<JsonNode> total(int n) {
        return r -> r.path("total").asInt() == n;
    }

    // ------------------------------------------------------------------ tests

    @Test
    void typoStillFindsTheListing() throws Exception {
        send(listing(tag + "-1", 10, "Pulover"));
        await(total(1));

        indices.refresh();
        String body = mvc.perform(get("/api/search").param("q", "pulovr " + tag)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode r = OpenSearchHttp.JSON.readTree(body);
        assertThat(ids(r)).containsExactly(tag + "-1");
        JsonNode hit = r.path("items").get(0);
        assertThat(hit.path("price").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(hit.path("images").get(0).path("alt").asText()).isEqualTo("Photo of Pulover");
    }

    @Test
    void romanianStemmingAndAccentsMatch() throws Exception {
        send(listing(tag + "-1", 10, "Coșuri împletite"));
        await(total(1));
        indices.refresh();
        String body = mvc.perform(get("/api/search").param("q", "cos impletit " + tag)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(ids(OpenSearchHttp.JSON.readTree(body))).containsExactly(tag + "-1");
    }

    @Test
    void ecoFilterKeepsOnlyCleanDelivery() throws Exception {
        send(listing(tag + "-z", 10, "APPROVED", "Cana", "Home", List.of("clay"), "ZERO", 45.7, 24.1, 5_000));
        send(listing(tag + "-l", 10, "APPROVED", "Cana", "Home", List.of("clay"), "LOW", 45.7, 24.1, 5_000));
        send(listing(tag + "-s", 10, "APPROVED", "Cana", "Home", List.of("clay"), "STANDARD", 45.7, 24.1, 5_000));
        await(total(3));

        assertThat(ids(search("deliveryEmission", "ZERO"))).containsExactly(tag + "-z");
        JsonNode low = search("deliveryEmission", "LOW");
        assertThat(ids(low)).containsExactlyInAnyOrder(tag + "-z", tag + "-l");
        // disjunctive: the emission facet still counts all three levels under its own filter
        assertThat(low.path("facets").path("deliveryEmission")).hasSize(3);
    }

    @Test
    void nearMeSortsByDistanceAndRadiusCuts() throws Exception {
        send(listing(tag + "-cluj", 10, "APPROVED", "Vas", "Home", List.of("clay"), "ZERO", 46.77, 23.62, 5_000));
        send(listing(tag + "-sibiu", 10, "APPROVED", "Vas", "Home", List.of("clay"), "ZERO", 45.80, 24.13, 5_000));
        send(listing(tag + "-buc", 10, "APPROVED", "Vas", "Home", List.of("clay"), "ZERO", 44.43, 26.10, 5_000));
        await(total(3));

        JsonNode near = search("near", "45.79,24.15", "sort", "distance");
        assertThat(ids(near)).containsExactly(tag + "-sibiu", tag + "-cluj", tag + "-buc");
        assertThat(near.path("items").get(0).path("distanceKm").asDouble()).isLessThan(5);

        assertThat(ids(search("near", "45.79,24.15", "radiusKm", "150")))
            .containsExactlyInAnyOrder(tag + "-sibiu", tag + "-cluj");
    }

    @Test
    void archivedListingDisappearsAndALateOlderEventCannotBringItBack() throws Exception {
        String id = tag + "-a";
        send(listing(id, 10, "Covor"));
        await(total(1));

        send(listing(id, 20, "ARCHIVED", "Covor", "Home", List.of("wool"), "ZERO", 45.7, 24.1, 10_000));
        await(total(0));

        send(listing(id, 15, "Covor")); // redelivered approval from before the archive
        Thread.sleep(1_500);
        assertThat(await(total(0)).path("items")).isEmpty();
    }

    @Test
    void outOfOrderEditsKeepTheNewestState() throws Exception {
        String id = tag + "-o";
        send(listing(id, 30, "APPROVED", "Fular nou", "Clothing", List.of("wool"), "ZERO", 45.7, 24.1, 9_900));
        await(r -> r.path("total").asInt() == 1 && r.path("items").get(0).path("priceCents").asLong() == 9_900);

        send(listing(id, 29, "APPROVED", "Fular vechi", "Clothing", List.of("wool"), "ZERO", 45.7, 24.1, 1_000));
        Thread.sleep(1_500);
        JsonNode r = await(total(1));
        assertThat(r.path("items").get(0).path("priceCents").asLong()).isEqualTo(9_900);
        assertThat(r.path("items").get(0).path("name").asText()).startsWith("Fular nou");
    }

    @Test
    void stockEventsArriveInAnyOrderAndFeedInStock() throws Exception {
        String id = tag + "-s";
        send(new StockChanged(id, "seller-1", 4, 5, true, 7, Instant.now())); // before the listing exists
        Thread.sleep(500);
        assertThat(search().path("total").asInt()).as("a stock stub is never a hit").isZero();

        send(listing(id, 10, "Lumanare"));
        JsonNode r = await(total(1), "inStock", "true");
        assertThat(r.path("items").get(0).path("inStock").asBoolean()).isTrue();

        send(new StockChanged(id, "seller-1", 0, 5, true, 8, Instant.now()));
        send(new StockChanged(id, "seller-1", 9, 5, true, 6, Instant.now())); // older, ignored
        await(total(0), "inStock", "true");
        assertThat(search().path("items").get(0).path("inStock").asBoolean()).isFalse();
    }

    @Test
    void facetsCountEveryOtherValueOfTheChosenFacet() throws Exception {
        send(listing(tag + "-w", 10, "APPROVED", "Pled", "Home", List.of("wool"), "ZERO", 45.7, 24.1, 4_000));
        send(listing(tag + "-l", 10, "APPROVED", "Pled", "Home", List.of("linen"), "ZERO", 45.7, 24.1, 30_000));
        send(listing(tag + "-c", 10, "APPROVED", "Pled", "Clothing", List.of("linen"), "ZERO", 45.7, 24.1, 60_000));
        await(total(3));

        JsonNode r = search("material", "wool");
        assertThat(ids(r)).containsExactly(tag + "-w");
        assertThat(r.path("total").asInt()).isEqualTo(1);
        Map<String, Integer> materials = new java.util.HashMap<>();
        r.path("facets").path("materials").forEach(b -> materials.put(b.path("value").asText(), b.path("count").asInt()));
        assertThat(materials).containsEntry("wool", 1).containsEntry("linen", 2);
        // other facets are narrowed by the material filter
        assertThat(r.path("facets").path("category")).hasSize(1);

        JsonNode price = search("maxPrice", "100");
        assertThat(ids(price)).containsExactly(tag + "-w");
        JsonNode buckets = price.path("facets").path("price");
        assertThat(buckets.get(0).path("key").asText()).isEqualTo("0-50");
        assertThat(buckets.get(0).path("count").asInt()).isEqualTo(1);
    }

    @Test
    void suggestCompletesNamesOfListingsForSale() throws Exception {
        send(listing(tag + "-1", 10, "Brățară"));
        send(listing(tag + "-2", 10, "PENDING", "Brățară", "Jewelry", List.of("silver"), "ZERO", 45.7, 24.1, 100));
        await(total(1));
        String body = mvc.perform(get("/api/search/suggest").param("q", "brat " + tag.substring(0, 6)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode s = OpenSearchHttp.JSON.readTree(body);
        assertThat(s).hasSize(1);
        assertThat(s.get(0).path("id").asText()).isEqualTo(tag + "-1");
    }

    @Test
    void malformedEventGoesToTheDeadLetterQueue() throws Exception {
        rabbit.convertAndSend(ProductChanged.EXCHANGE, ProductChanged.ROUTING_KEY,
                listing("", 0, "APPROVED", "Broken", "Home", List.of(), "ZERO", 0, 0, 1));
        Object dead = rabbit.receiveAndConvert("search.product-changed.dlq", 10_000);
        assertThat(dead).isInstanceOf(ProductChanged.class);
    }

    @Test
    void reindexSwapsToAFreshIndexWithoutDowntime() throws Exception {
        String id = tag + "-r";
        // in the catalog but its event was lost (e.g. dead-lettered while OpenSearch was down)
        SNAPSHOT.add(new ListingWriter.SnapshotItem(listing(id, 50, "Tava"), 2, 3));
        String before = indices.liveIndex();
        try {
            assertThat(search().path("total").asInt()).isZero();
            mvc.perform(post("/api/admin/search/reindex").header("Authorization",
                    TestTokens.bearer(TestTokens.admin()))).andExpect(status().isAccepted());

            long deadline = System.currentTimeMillis() + 30_000;
            while (reindex.status().state() == ReindexService.State.RUNNING) {
                assertThat(System.currentTimeMillis()).isLessThan(deadline);
                assertThat(search().path("total").asInt()).as("searches keep working").isGreaterThanOrEqualTo(0);
                Thread.sleep(50);
            }
            assertThat(reindex.status().state()).isEqualTo(ReindexService.State.DONE);
            assertThat(indices.liveIndex()).isNotEqualTo(before);
            assertThat(indices.buildingIndex()).isNull();
            assertThat(SNAPSHOT_KEYS).contains("test-internal-key");

            JsonNode r = search("inStock", "true");
            assertThat(ids(r)).containsExactly(id);
            // the snapshot's stock version is kept: an older stock event changes nothing
            send(new StockChanged(id, "seller-1", 0, 5, true, 2, Instant.now()));
            Thread.sleep(1_000);
            assertThat(ids(await(total(1), "inStock", "true"))).containsExactly(id);
        } finally {
            SNAPSHOT.clear();
        }
    }
}
