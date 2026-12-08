package com.wovely.products.messaging;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.events.ProductChanged;
import com.wovely.products.models.ListingImage;
import com.wovely.products.models.Product;
import com.wovely.products.models.Review;

/**
 * Outbox relay for listings (PLAN.md 8.2, same pattern as inventory's StockEventRelay, ADR 0001): publishes the
 * <em>current</em> state of every listing marked {@code outboxPending}, with publisher confirms, then clears the mark
 * only if {@code contentVersion} is still the one published. A write that happened meanwhile stays pending and goes
 * out next round. At-least-once delivery; consumers keep the newest version.
 */
@Component
public class ProductEventRelay {

    private static final Logger logger = LoggerFactory.getLogger(ProductEventRelay.class);
    static final int BATCH = 200;

    private final MongoTemplate mongo;
    private final RabbitTemplate rabbit;

    public ProductEventRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        this.mongo = mongo;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelayString = "${products.outbox.poll-ms:250}")
    public void publishPending() {
        List<Product> pending = mongo.find(new Query(where("outboxPending").is(true))
                .with(Sort.by("contentVersion")).limit(BATCH), Product.class);
        if (pending.isEmpty()) {
            return;
        }
        Map<String, Rating> ratings = ratings(pending.stream().map(Product::getId).toList());
        for (Product p : pending) {
            try {
                publish(toEvent(p, ratings.getOrDefault(p.getId(), Rating.NONE)));
            } catch (RuntimeException e) {
                // Broker down or unconfirmed: leave it pending and retry on the next run.
                logger.warn("Listing event for {} v{} not published yet: {}", p.getId(), p.getContentVersion(),
                        e.getMessage());
                return;
            }
        }
    }

    public void publish(ProductChanged event) {
        rabbit.invoke(ops -> {
            ops.convertAndSend(ProductChanged.EXCHANGE, ProductChanged.ROUTING_KEY, event, m -> {
                m.getMessageProperties().setMessageId(event.productId() + ":" + event.version());
                return m;
            });
            ops.waitForConfirmsOrDie(5_000);
            return null;
        });
        mongo.updateFirst(new Query(where("_id").is(event.productId()).and("contentVersion").is(event.version())),
                new Update().set("outboxPending", false), Product.class);
    }

    /** Average rating and number of reviews per listing. */
    public record Rating(double average, int count) {
        static final Rating NONE = new Rating(0, 0);
    }

    public Map<String, Rating> ratings(Collection<String> productIds) {
        Map<String, Rating> out = new HashMap<>();
        if (productIds.isEmpty()) {
            return out;
        }
        Aggregation agg = Aggregation.newAggregation(
                Aggregation.match(where("productId").in(productIds)),
                Aggregation.group("productId").avg("rating").as("average").count().as("count"));
        for (Document d : mongo.aggregate(agg, Review.class, Document.class).getMappedResults()) {
            Number avg = (Number) d.get("average");
            Number count = (Number) d.get("count");
            out.put(d.getString("_id"), new Rating(avg == null ? 0 : Math.round(avg.doubleValue() * 100) / 100.0,
                    count == null ? 0 : count.intValue()));
        }
        return out;
    }

    /** The listing as buyers see it; also used for the reindex snapshot. */
    public static ProductChanged toEvent(Product p, Rating rating) {
        ListingImage first = p.getImages().isEmpty() ? null : p.getImages().get(0);
        ProductChanged.Cover cover = first == null ? null
                : new ProductChanged.Cover(first.mediaId(), first.alt(), first.width(), first.height(), first.urls());
        return new ProductChanged(p.getId(), p.getSellerId(),
                p.getContentVersion() == null ? 0 : p.getContentVersion(), p.getStatus(), p.getName(),
                p.getDescription(), p.getCategory(), p.getCategoryPath(),
                p.getMaterials() == null ? List.of() : List.copyOf(p.getMaterials()), p.getCity(), p.getRegion(),
                p.getLatitude(), p.getLongitude(),
                p.getDeliveryEmission() == null ? null : p.getDeliveryEmission().name(),
                Boolean.TRUE.equals(p.getLocalPickup()), Boolean.TRUE.equals(p.getHandmade()),
                p.getPriceCents() == null ? 0 : p.getPriceCents(), cover, rating.average(), rating.count(),
                listedAt(p.getId()), Instant.now(),
                p.getImages().stream().map(ListingImage::mediaId).filter(id -> id != null).toList());
    }

    static Instant listedAt(String id) {
        return id != null && ObjectId.isValid(id) ? new ObjectId(id).getDate().toInstant() : null;
    }
}
