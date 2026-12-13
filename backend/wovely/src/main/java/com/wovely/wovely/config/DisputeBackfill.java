package com.wovely.wovely.config;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.util.Date;
import java.util.List;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;

/**
 * One-off, idempotent: orders an admin marked as disputed before PLAN.md 9.2 get a dispute that can be decided or released.
 * The status before comes from the order's timeline; without one, DELIVERED if it has a delivery date, else SHIPPED.
 */
@Component
public class DisputeBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DisputeBackfill.class);

    private final MongoTemplate mongo;

    public DisputeBackfill(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void run(ApplicationArguments args) {
        int converted = backfill();
        if (converted > 0) {
            log.info("{} order(s) disputed earlier got a dispute", converted);
        }
    }

    public int backfill() {
        int converted = 0;
        Query old = new Query(where("status").is("DISPUTED").and("dispute").exists(false));
        for (Document o : mongo.find(old, Document.class, "orders")) {
            Document marked = o.getList("status_history", Document.class, List.of()).stream()
                    .filter(c -> "DISPUTED".equals(c.getString("to"))).reduce((a, b) -> b).orElse(new Document());
            Date at = marked.getDate("at") != null ? marked.getDate("at") : new Date();
            String previous = marked.getString("from") != null ? marked.getString("from")
                    : o.getDate("deliveredAt") != null ? "DELIVERED" : "SHIPPED";
            String text = o.getString("dispute_reason") == null ? "Put on hold by Wovely" : o.getString("dispute_reason");
            Document dispute = new Document("state", EDisputeState.UNDER_REVIEW.name()).append("reason", EDisputeReason.OTHER.name())
                    .append("openedBy", "ADMIN").append("openedAt", at).append("sellerSilent", false).append("previousStatus", previous)
                    .append("messages", List.of(new Document("authorId", marked.getString("actorId")).append("authorRole", "ADMIN")
                            .append("at", at).append("text", text)));
            converted += mongo.updateFirst(new Query(where("_id").is(o.get("_id")).and("dispute").exists(false)),
                    // by collection name: mapped through Order, "dispute_reason" would be read as dispute.reason
                    new Update().set("dispute", dispute).unset("is_disputed").unset("dispute_reason").inc("version", 1L), "orders")
                    .getModifiedCount();
        }
        return converted;
    }
}
