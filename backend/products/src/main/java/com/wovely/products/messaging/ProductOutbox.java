package com.wovely.products.messaging;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import com.wovely.products.models.Product;

/**
 * Outbox writes that don't go through a listing save (PLAN.md 8.2).
 * <ul>
 *   <li>{@link #touch}: a new review changes the listing's rating, so the listing is published again; one atomic
 *       update raises the version and sets the flag.</li>
 *   <li>Start-up backfill: listings written before the outbox existed have no version; they are marked once
 *       (version 1, below any clock version), so the search index fills without a manual reindex. Idempotent.</li>
 * </ul>
 */
@Component
public class ProductOutbox implements ApplicationRunner {

    private static final Logger logger = LoggerFactory.getLogger(ProductOutbox.class);

    private final MongoTemplate mongo;

    public ProductOutbox(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Publish {@code productId} again (its rating changed). A missing listing is ignored. */
    public void touch(String productId) {
        mongo.updateFirst(new Query(where("_id").is(productId)),
                new Update().max("contentVersion", ProductOutboxCallback.nextVersion(null)).set("outboxPending", true),
                Product.class);
    }

    @Override
    public void run(ApplicationArguments args) {
        long marked = backfill();
        if (marked > 0) {
            logger.info("Outbox backfill: {} listings queued for ProductChanged", marked);
        }
    }

    /** @return number of listings marked */
    public long backfill() {
        return mongo.updateMulti(new Query(where("contentVersion").exists(false)),
                new Update().set("contentVersion", 1L).set("outboxPending", true), Product.class).getModifiedCount();
    }
}
