package com.wovely.wovely.repository;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.EReturnStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.ReturnRequest;

/** MongoDB queries of the order timers (PLAN.md 10.3). */
@Repository
public class OrderTimerStore {

    private final MongoTemplate mongo;

    public OrderTimerStore(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Ids of orders that have been in {@code status} since before {@code cutoff}. */
    public List<String> findDue(EOrderStatus status, Date cutoff) {
        Query q = new Query(due(status, cutoff));
        q.fields().include("_id");
        return mongo.find(q, Order.class).stream().map(Order::getId).toList();
    }

    /** The order as it is now, if it is still due. */
    public Optional<Order> stillDue(String id, EOrderStatus status, Date cutoff) {
        return Optional.ofNullable(mongo.findOne(
                new Query(new Criteria().andOperator(where("_id").is(id), due(status, cutoff))), Order.class));
    }

    /**
     * A return that is neither refunded nor denied (unknown legacy statuses count as open, EReturnStatus#fromStored), or one
     * denied so recently that the buyer can still dispute it (PLAN.md 9.2).
     */
    public boolean hasOpenReturn(String orderId, Date deniedSince) {
        return mongo.exists(new Query(where("orderId").is(orderId).orOperator(
                where("status").nin(EReturnStatus.REFUNDED.name(), EReturnStatus.DENIED.name()),
                where("status").is(EReturnStatus.DENIED.name()).and("decidedAt").gt(deniedSince))), ReturnRequest.class);
    }

    private static Criteria due(EOrderStatus status, Date cutoff) {
        Criteria since = status == EOrderStatus.DELIVERED
                // same rule as Order#getReturnDeadline: orders from before deliveredAt existed count from createdAt
                ? new Criteria().orOperator(where("deliveredAt").lt(cutoff),
                        where("deliveredAt").is(null).and("created_at").lt(cutoff))
                // an admin may have put the order back to this status later than it was created
                : where("created_at").lt(cutoff).and("status_history")
                        .not().elemMatch(where("to").is(status).and("at").gte(cutoff));
        return new Criteria().andOperator(
                where("status").is(status), since);
    }
}
