package com.wovely.products;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.common.events.ProductChanged;
import com.wovely.products.messaging.ProductEventRelay;
import com.wovely.products.messaging.ProductOutbox;
import com.wovely.products.models.Product;
import com.wovely.products.models.Review;
import com.wovely.products.repository.ProductRepository;
import com.wovely.products.repository.ReviewRepository;
import com.wovely.products.support.AbstractMongoIT;

/** PLAN.md 8.2 — listing writes reach RabbitMQ as ProductChanged through the outbox (real Mongo + RabbitMQ). */
class ProductOutboxIT extends AbstractMongoIT {

    @Autowired ProductRepository products;
    @Autowired ReviewRepository reviews;
    @Autowired ProductOutbox outbox;
    @Autowired ProductEventRelay relay;
    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired MongoTemplate mongo;
    @Autowired MockMvc mvc;

    private Queue queue;

    @BeforeEach
    void listen() {
        queue = new Queue("it.product-changed." + java.util.UUID.randomUUID(), true, false, false); // RabbitMQ 4 refuses transient shared queues and AnonymousQueue's locator
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(new TopicExchange(ProductChanged.EXCHANGE))
                .with(ProductChanged.ROUTING_KEY));
    }

    @org.junit.jupiter.api.AfterEach
    void stopListening() {
        admin.deleteQueue(queue.getName());
    }

    private Product listing(String name) {
        Product p = new Product(name, "Hand-woven", 4_250L, "seller-outbox", null, "Home", "Home > Decor",
                List.of("wool"), "Sibiu", "Sibiu", 45.8, 24.1, "Low", "Courier", true, 0, 1);
        p.setStatus("APPROVED");
        return products.save(p);
    }

    /** Events for {@code productId} until one with {@code version} arrives. */
    private List<ProductChanged> eventsUntil(String productId, long version) {
        List<ProductChanged> got = new ArrayList<>();
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Object o = rabbit.receiveAndConvert(queue.getName(), 200);
            if (o instanceof ProductChanged e && e.productId().equals(productId)) {
                got.add(e);
                if (e.version() >= version) {
                    return got;
                }
            }
        }
        throw new AssertionError("no event v" + version + " for " + productId + ", got " + got);
    }

    private static ProductChanged last(List<ProductChanged> events) {
        return events.get(events.size() - 1);
    }

    private boolean pending(String id) {
        return Boolean.TRUE.equals(products.findById(id).orElseThrow().getOutboxPending());
    }

    private void awaitNotPending(String id) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Duration.ofSeconds(10).toMillis();
        while (System.currentTimeMillis() < deadline && pending(id)) {
            Thread.sleep(50);
        }
        assertThat(pending(id)).isFalse();
    }

    @Test
    void savedListingIsPublishedAndTheFlagCleared() throws Exception {
        Product saved = listing("Outbox basket");
        assertThat(saved.getOutboxPending()).isTrue();

        List<ProductChanged> events = eventsUntil(saved.getId(), saved.getContentVersion());
        ProductChanged last = events.get(events.size() - 1);
        assertThat(last.name()).isEqualTo("Outbox basket");
        assertThat(last.priceCents()).isEqualTo(4_250L);
        assertThat(last.status()).isEqualTo("APPROVED");
        awaitNotPending(saved.getId());
    }

    @Test
    void archivingPublishesTheHiddenState() throws Exception {
        Product saved = listing("Outbox mug");
        saved.setStatus(Product.ARCHIVED);
        Product archived = products.save(saved);
        ProductChanged last = last(eventsUntil(archived.getId(), archived.getContentVersion()));
        assertThat(last.forSale()).isFalse();
        assertThat(last.version()).isGreaterThan(0);
    }

    @Test
    void aReviewRepublishesWithTheNewRating() throws Exception {
        Product saved = listing("Outbox vase");
        awaitNotPending(saved.getId());
        reviews.save(new Review(saved.getId(), "buyer-x", "buyer", 4, "Nice"));
        outbox.touch(saved.getId());
        long touched = products.findById(saved.getId()).orElseThrow().getContentVersion();
        assertThat(touched).isGreaterThan(saved.getContentVersion());

        ProductChanged last = last(eventsUntil(saved.getId(), touched));
        assertThat(last.reviewCount()).isEqualTo(1);
        assertThat(last.ratingAverage()).isEqualTo(4.0);
    }

    @Test
    void aWriteDuringPublishingStaysPending() throws Exception {
        Product saved = listing("Outbox scarf");
        ProductChanged stale = ProductEventRelay.toEvent(saved, new ProductEventRelay.Rating(0, 0));
        saved.setName("Outbox scarf, renamed");
        Product renamed = products.save(saved); // newer version written after `stale` was read
        relay.publish(stale);
        // the clear is guarded by the version: the rename must still go out
        ProductChanged last = last(eventsUntil(renamed.getId(), renamed.getContentVersion()));
        assertThat(last.name()).isEqualTo("Outbox scarf, renamed");
    }

    @Test
    void legacyListingsAreBackfilledOnce() {
        String id = new org.bson.types.ObjectId().toHexString();
        mongo.getCollection("products").insertOne(new Document("_id", new org.bson.types.ObjectId(id))
                .append("name", "Legacy rug").append("status", "APPROVED").append("priceCents", 100L));
        assertThat(outbox.backfill()).isGreaterThanOrEqualTo(1);
        assertThat(outbox.backfill()).as("idempotent").isZero();
        Product legacy = products.findById(id).orElseThrow();
        assertThat(legacy.getContentVersion()).isEqualTo(1L);
    }

    @Test
    void snapshotPagesThroughEveryListingWithTheInternalKeyOnly() throws Exception {
        Product a = listing("Snapshot A");
        mvc.perform(get("/internal/products/snapshot")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/products/snapshot").header("X-Internal-Api-Key", "wrong"))
            .andExpect(status().isUnauthorized());

        String after = new org.bson.types.ObjectId(a.getId()).toHexString();
        // the page right before A ends with A's predecessor; asking after A's predecessor returns A first
        String body = mvc.perform(get("/internal/products/snapshot").param("limit", "1")
                .header("X-Internal-Api-Key", "test-internal-key"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.next").isString())
            .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"stockVersion\"");

        mvc.perform(get("/internal/products/snapshot").param("after", after).param("limit", "500")
                .header("X-Internal-Api-Key", "test-internal-key"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.product.productId == '" + a.getId() + "')]").isEmpty());
    }

    @Autowired com.wovely.products.services.ListingService listings;
    @Autowired com.wovely.products.messaging.ModerationEventRelay moderationRelay;

    @Test
    void aModerationDecisionIsPublishedForTheSellerAndLeavesTheListing() throws Exception {
        Queue decisions = new Queue("it.listing-moderated." + java.util.UUID.randomUUID(), true, false, false);
        admin.declareQueue(decisions);
        admin.declareBinding(BindingBuilder.bind(decisions).to(new TopicExchange(ProductChanged.EXCHANGE))
                .with(com.wovely.common.events.ListingModerated.ROUTING_KEY));
        try {
            Product p = listing("Moderated mug");
            p.setStatus("PENDING");
            products.save(p);

            listings.moderate(p.getId(), "NEEDS_CHANGES", "Add a photo of the base");
            moderationRelay.publishPending();

            org.springframework.amqp.core.Message m = rabbit.receive(decisions.getName(), 10_000);
            assertThat(m).isNotNull();
            String body = new String(m.getBody(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(body).contains("\"status\":\"NEEDS_CHANGES\"").contains("Moderated mug")
                    .contains("Add a photo of the base");
            assertThat(m.getMessageProperties().getMessageId()).isNotBlank();
            assertThat(products.findById(p.getId()).orElseThrow().getModerationOutbox()).isEmpty();
        } finally {
            admin.deleteQueue(decisions.getName());
        }
    }
}
