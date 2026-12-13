package com.wovely.wovely.services;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.repository.OrderTimerStore;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Order lifecycle timers (PLAN.md 10.3), so money never waits forever on a person who doesn't click:
 * <ul>
 *   <li>PENDING orders the seller didn't confirm in time are cancelled: stock released, buyer refunded.</li>
 *   <li>DELIVERED orders are completed when the return window has closed, unless a return or dispute is open:
 *       the escrow goes to the seller.</li>
 * </ul>
 * Both go through {@link OrderService#applyTimer}, i.e. {@link OrderStatusPolicy} with the SYSTEM actor. Money and stock
 * follow the saved order, and a save based on an outdated order fails, so a run can be repeated or overlap with another.
 */
@Service
public class OrderTimerService {

    public static final String CANCEL_LOCK = "orders.cancel-unconfirmed";
    public static final String COMPLETE_LOCK = "orders.complete-delivered";

    private static final Logger log = LoggerFactory.getLogger(OrderTimerService.class);

    private final OrderTimerStore store;
    private final OrderService orders;
    private final Clock clock;
    private final Duration pendingExpiry;

    public OrderTimerService(OrderTimerStore store, OrderService orders, Clock clock,
            @Value("${orders.timers.pending-expiry:PT48H}") Duration pendingExpiry) {
        this.store = store;
        this.orders = orders;
        this.clock = clock;
        this.pendingExpiry = pendingExpiry;
    }

    @Scheduled(fixedDelayString = "${orders.timers.interval:PT5M}", initialDelayString = "${orders.timers.interval:PT5M}")
    @SchedulerLock(name = CANCEL_LOCK)
    public void cancelUnconfirmed() {
        settle(EOrderStatus.PENDING, pendingExpiry, id -> true, EOrderStatus.CANCELLED,
                "Not confirmed by the seller within " + (pendingExpiry.toHours() > 0 ? pendingExpiry.toHours() + " hours"
                        : pendingExpiry.toMinutes() + " minutes"));
    }

    @Scheduled(fixedDelayString = "${orders.timers.interval:PT5M}", initialDelayString = "${orders.timers.interval:PT5M}")
    @SchedulerLock(name = COMPLETE_LOCK)
    public void completeDelivered() {
        settle(EOrderStatus.DELIVERED, Duration.ofDays(Order.RETURN_WINDOW_DAYS), id -> !store.hasOpenReturn(id,
                        Date.from(clock.instant().minus(DisputeRules.AFTER_DENIAL))),
                EOrderStatus.COMPLETED, "The " + Order.RETURN_WINDOW_DAYS + "-day return window has closed");
    }

    private void settle(EOrderStatus from, Duration age, Predicate<String> ready, EOrderStatus to, String reason) {
        Instant now = clock.instant();
        Date cutoff = Date.from(now.minus(age));
        int settled = 0;
        for (String id : store.findDue(from, cutoff)) {
            try {
                var order = store.stillDue(id, from, cutoff); // first: whatever changes after this makes our save fail
                if (order.isPresent() && ready.test(id)) {
                    orders.applyTimer(order.get(), to, reason);
                    settled++;
                }
            } catch (OptimisticLockingFailureException e) {
                log.info("Order {} changed while its timer ran; left as it is", id);
            } catch (RuntimeException e) {
                // Nothing was saved, so nothing happened (PLAN.md 8.4): the order is still due and the next run tries again
                log.error("Timer could not move order {} from {} to {} yet", id, from, to, e);
            }
        }
        if (settled > 0) {
            log.info("Timer moved {} order(s) from {} to {}", settled, from, to);
        }
    }
}
