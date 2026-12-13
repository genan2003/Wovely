package com.wovely.wovely.checkout;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import com.wovely.wovely.checkout.Checkout.State;
import com.wovely.wovely.models.Order;

/**
 * Checkouts in MongoDB. Every change names the state it expects, in one atomic update: if the request and the recovery job
 * both want to decide a checkout, one of them gets an empty answer and has to stop.
 */
@Repository
public class CheckoutStore {

    static final int BATCH = 100;
    private static final EnumSet<State> UNFINISHED = EnumSet.complementOf(EnumSet.of(State.DONE, State.FAILED));

    private final MongoTemplate mongo;
    private final Clock clock;

    public CheckoutStore(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    public Checkout start(Order order, List<Checkout.Line> lines) {
        Document draft = new Document();
        mongo.getConverter().write(order, draft);
        return mongo.insert(Checkout.start(order.getId(), order.getSellerId(), lines, draft, now()));
    }

    public Order orderOf(Checkout c) {
        return mongo.getConverter().read(Order.class, c.getDraft());
    }

    /** Notes, before asking, that line {@code index} is being reserved. */
    public Optional<Checkout> reserving(String id, int index) {
        return change(id, EnumSet.of(State.RESERVING), new Update().set("linesTried", index + 1));
    }

    /** Notes, before asking, that the money is being held. */
    public Optional<Checkout> holding(String id) {
        return change(id, EnumSet.of(State.RESERVING), new Update().set("state", State.HOLDING).set("holdTried", true));
    }

    public Optional<Checkout> confirming(String id) {
        return change(id, EnumSet.of(State.HOLDING), new Update().set("state", State.CONFIRMING));
    }

    /** Empty if the checkout is already past the point where it can be undone. */
    public Optional<Checkout> compensating(String id) {
        return change(id, EnumSet.of(State.RESERVING, State.HOLDING, State.COMPENSATING),
                new Update().set("state", State.COMPENSATING));
    }

    public boolean isFailed(String id) {
        return mongo.exists(new Query(where("_id").is(id).and("state").is(State.FAILED)), Checkout.class);
    }

    /** CONFIRMING → DONE or COMPENSATING → FAILED; forgets the draft, which holds an address. */
    public void finish(String id, State end) {
        State from = end == State.DONE ? State.CONFIRMING : State.COMPENSATING;
        change(id, EnumSet.of(from), new Update().set("state", end).set("finishedAt", now()).unset("draft"));
    }

    /** Unfinished checkouts without a sign of life since {@code before}, oldest first. */
    public List<Checkout> abandoned(Instant before) {
        return mongo.find(new Query(where("state").in(UNFINISHED).and("touchedAt").lt(Date.from(before)))
                .with(Sort.by("touchedAt")).limit(BATCH), Checkout.class);
    }

    /** Unfinished checkouts that began before {@code before}, however often somebody tried to finish them. */
    public long countUnfinished(Instant before) {
        return mongo.count(new Query(where("state").in(UNFINISHED).and("createdAt").lt(Date.from(before))), Checkout.class);
    }

    private Optional<Checkout> change(String id, Collection<State> from, Update update) {
        return Optional.ofNullable(mongo.findAndModify(new Query(where("_id").is(id).and("state").in(from)),
                update.set("touchedAt", now()), FindAndModifyOptions.options().returnNew(true), Checkout.class));
    }

    private Date now() {
        return Date.from(clock.instant());
    }
}
