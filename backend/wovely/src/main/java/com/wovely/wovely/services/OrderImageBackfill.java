package com.wovely.wovely.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.CatalogClient;

/**
 * Order items keep a snapshot of the product picture. Before PLAN.md 7.2 that was the seller's external URL, which
 * the CSP no longer allows; once products has imported the listing's photo, this replaces the snapshot with the
 * product's same-origin cover ({@code /img/…}). Items whose product has no photo yet are left for a later round; the
 * job stops after {@value #IDLE_ROUNDS} rounds without progress (the UI shows the placeholder for those).
 */
@Component
@ConditionalOnProperty(name = "wovely.order-image-backfill.enabled", havingValue = "true", matchIfMissing = true)
public class OrderImageBackfill {

    private static final Logger log = LoggerFactory.getLogger(OrderImageBackfill.class);
    static final int BATCH = 200;
    public static final int IDLE_ROUNDS = 3;

    private final MongoTemplate mongo;
    private final CatalogClient catalog;
    private int idleRounds;

    public OrderImageBackfill(MongoTemplate mongo, CatalogClient catalog) {
        this.mongo = mongo;
        this.catalog = catalog;
    }

    @Scheduled(initialDelayString = "${wovely.order-image-backfill.initial-delay-ms:60000}",
            fixedDelayString = "${wovely.order-image-backfill.interval-ms:600000}")
    public void scheduled() {
        if (idleRounds < IDLE_ROUNDS) {
            idleRounds = run() > 0 ? 0 : idleRounds + 1;
        }
    }

    /** One round; returns how many order items now point at a same-origin photo. */
    public int run() {
        List<Document> orders = mongo.find(Query.query(where("items.imageUrl").regex("^https?://", "i")).limit(BATCH),
                Document.class, "orders");
        Map<String, String> covers = new HashMap<>();
        int fixed = 0;
        for (Document order : orders) {
            List<Document> items = order.getList("items", Document.class);
            boolean changed = false;
            for (Document item : items) {
                String url = item.getString("imageUrl");
                if (url == null || !url.matches("(?i)^https?://.*")) {
                    continue;
                }
                String cover = covers.computeIfAbsent(item.getString("productId"), this::cover);
                if (cover != null && cover.startsWith("/")) {
                    item.put("imageUrl", cover);
                    changed = true;
                    fixed++;
                }
            }
            if (changed) {
                mongo.updateFirst(Query.query(where("_id").is(order.get("_id"))), new Update().set("items", items), "orders");
            }
        }
        if (fixed > 0) {
            log.info("Order image backfill: {} item(s) now show the imported product photo", fixed);
        }
        return fixed;
    }

    private String cover(String productId) {
        if (productId == null) {
            return null;
        }
        try {
            CatalogClient.ProductSnapshot product = catalog.getProduct(productId);
            return product == null ? null : product.imageUrl();
        } catch (ApiException e) {
            return null;
        }
    }
}
