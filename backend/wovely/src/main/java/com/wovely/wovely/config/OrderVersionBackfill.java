package com.wovely.wovely.config;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/**
 * Gives orders from before PLAN.md 8.4 a version. Spring Data takes a document without one for new and would try to insert
 * it again, so this has to happen before anything can save an order: while the application starts, not after.
 */
@Component
public class OrderVersionBackfill implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(OrderVersionBackfill.class);

    private final MongoTemplate mongo;

    public OrderVersionBackfill(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void afterPropertiesSet() {
        long updated = backfill();
        if (updated > 0) {
            log.info("{} order(s) got a version", updated);
        }
    }

    public long backfill() {
        return mongo.updateMulti(new Query(where("version").is(null)), new Update().set("version", 0L), "orders")
                .getModifiedCount();
    }
}
