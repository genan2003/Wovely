package com.wovely.wovely.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.PaymentsClient;
import com.wovely.wovely.models.Order;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Keeps the money held for an order in step with its total when the seller edits it (PLAN.md 8.4). The buyer may not have
 * enough, so payments is asked directly, before the order is saved. The order is marked first: if core dies in between,
 * {@link #repair} sets the hold back to what the saved order says.
 */
@Service
public class OrderHoldService {

    private static final Logger log = LoggerFactory.getLogger(OrderHoldService.class);

    private final MongoTemplate mongo;
    private final PaymentsClient payments;
    private final Clock clock;
    private final Duration age;

    public OrderHoldService(MongoTemplate mongo, PaymentsClient payments, Clock clock,
            @Value("${checkout.recovery.after:PT2M}") Duration age) {
        this.mongo = mongo;
        this.payments = payments;
        this.clock = clock;
        this.age = age;
    }

    /** Marks the order as being edited; fails if it changed since it was read. The mark ends with the next save. */
    public void begin(Order order) {
        Order marked = mongo.findAndModify(
                new Query(where("_id").is(order.getId()).and("version").is(order.getVersion())),
                new Update().set("editPendingSince", Date.from(clock.instant())),
                FindAndModifyOptions.options().returnNew(true), Order.class);
        if (marked == null) {
            throw new OptimisticLockingFailureException("Order " + order.getId() + " changed while it was being edited");
        }
        order.setVersion(marked.getVersion());
    }

    /** Charges or returns the difference between what is held and the order's new total. */
    public void matchTotal(Order order) {
        if (order.getPaidCents() != null && !order.getPaidCents().equals(order.getTotalCents())) {
            payments.changeHold(order.getId(), UUID.randomUUID().toString(), order.getTotalCents());
            order.setPaidCents(order.getTotalCents());
        }
    }

    @Scheduled(fixedDelayString = "${checkout.recovery.interval:PT1M}", initialDelayString = "${checkout.recovery.interval:PT1M}")
    @SchedulerLock(name = "orders.repair-holds")
    public void repair() {
        Query left = new Query(where("editPendingSince").lt(Date.from(clock.instant().minus(age)))).limit(100);
        for (Order order : mongo.find(left, Order.class)) {
            try {
                if (order.getPaidCents() != null) {
                    payments.changeHold(order.getId(), "repair-" + UUID.randomUUID(), order.getPaidCents());
                }
            } catch (ApiException e) {
                if (e.getStatus() != HttpStatus.CONFLICT) {
                    log.warn("Hold of order {} not repaired yet: {}", order.getId(), e.getMessage());
                    continue;
                }
                // refunded or paid out meanwhile: there is no hold to repair
                log.info("Hold of order {} needs no repair: {}", order.getId(), e.getMessage());
            }
            mongo.updateFirst(new Query(where("_id").is(order.getId()).and("editPendingSince").is(order.getEditPendingSince())),
                    new Update().unset("editPendingSince"), Order.class);
        }
    }
}
