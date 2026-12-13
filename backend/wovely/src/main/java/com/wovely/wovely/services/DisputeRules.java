package com.wovely.wovely.services;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.EReturnStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.models.ReturnRequest;

/** When a buyer can dispute an order (PLAN.md 9.2). Nothing here depends on a date or a number the seller can change. */
public final class DisputeRules {

    public static final Duration AFTER_DELIVERY = Duration.ofDays(Order.RETURN_WINDOW_DAYS);
    /** A return may be denied after the 30 days; the buyer still needs time to react. */
    public static final Duration AFTER_DENIAL = Duration.ofDays(7);
    /** Orders from before delivery options existed. */
    private static final int DEFAULT_PROMISE_DAYS = 7;

    private DisputeRules() {
    }

    /** Why {@code order} can't be disputed for {@code reason} right now, in words for the buyer; empty if it can. */
    public static Optional<String> refusal(Order order, EDisputeReason reason, List<ReturnRequest> returns, Instant now) {
        Optional<String> general = blocked(order, returns);
        if (general.isPresent()) {
            return general;
        }
        EOrderStatus status = order.getStatus();
        boolean delivered = status == EOrderStatus.DELIVERED;
        boolean arrived = delivered || status == EOrderStatus.COMPLETED;
        return switch (reason) {
            case NOT_RECEIVED -> status == EOrderStatus.SHIPPED
                    ? unless(!now.isBefore(promisedBy(order)), "This parcel can be reported missing from "
                            + java.time.LocalDate.ofInstant(promisedBy(order), java.time.ZoneId.of("Europe/Bucharest")))
                    : unless(delivered && withinThirtyDays(order, now), "This order can't be reported missing any more");
            case NOT_AS_DESCRIBED -> unless(arrived && withinThirtyDays(order, now), arrived
                    ? "The " + Order.RETURN_WINDOW_DAYS + " days to report a problem are over"
                    : "Wait until the order has arrived");
            case RETURN_DENIED -> unless(arrived && deniedRecently(order, returns, now),
                    "There is no denied return to appeal, or the time to do so is over");
            case OTHER -> Optional.of("Choose what is wrong with the order");
        };
    }

    /** What the buyer can report right now; empty if nothing. */
    public static List<EDisputeReason> openableReasons(Order order, List<ReturnRequest> returns, Instant now) {
        return Stream.of(EDisputeReason.values()).filter(r -> refusal(order, r, returns, now).isEmpty()).toList();
    }

    /** From when the buyer can open a dispute: now or earlier if it is possible already, null if it never will be. */
    public static Instant openableFrom(Order order, List<ReturnRequest> returns, Instant now) {
        if (blocked(order, returns).isPresent()) {
            return null;
        }
        if (order.getStatus() == EOrderStatus.SHIPPED) {
            return promisedBy(order);
        }
        return openableReasons(order, returns, now).isEmpty() ? null : now;
    }

    /** The completion timer must not pay the seller while a denied return can still be appealed. */
    static boolean appealable(ReturnRequest r, Instant now) {
        return EReturnStatus.fromStored(r.getStatus()) == EReturnStatus.DENIED && r.getDecidedAt() != null
                && now.isBefore(r.getDecidedAt().toInstant().plus(AFTER_DENIAL));
    }

    private static Optional<String> blocked(Order order, List<ReturnRequest> returns) {
        if (order.getPaidCents() == null) {
            return Optional.of("This order wasn't paid through Wovely");
        }
        if (order.getDispute() != null && order.getDispute().isDecided()) {
            return Optional.of("The dispute about this order was decided; that is final");
        }
        if (order.getStatus() == EOrderStatus.DISPUTED || (order.getDispute() != null && order.getDispute().isActive())) {
            return Optional.of("This order is already disputed");
        }
        if (order.getStatus() != EOrderStatus.SHIPPED && order.getStatus() != EOrderStatus.DELIVERED
                && order.getStatus() != EOrderStatus.COMPLETED) {
            return Optional.of("This order can't be disputed in its current status");
        }
        if (returns.stream().anyMatch(r -> !EReturnStatus.fromStored(r.getStatus()).isTerminal())) {
            return Optional.of("Wait until the return of this order is decided");
        }
        return Optional.empty();
    }

    private static boolean withinThirtyDays(Order order, Instant now) {
        Date start = order.getDeliveredAt() != null ? order.getDeliveredAt() : order.getCreatedAt();
        return start != null && now.isBefore(start.toInstant().plus(AFTER_DELIVERY));
    }

    private static boolean deniedRecently(Order order, List<ReturnRequest> returns, Instant now) {
        return returns.stream().anyMatch(r -> appealable(r, now)
                || (EReturnStatus.fromStored(r.getStatus()) == EReturnStatus.DENIED && withinThirtyDays(order, now)));
    }

    /** Shipping date plus the days of the delivery the buyer chose, not {@code estimatedDeliveryDays}. */
    private static Instant promisedBy(Order order) {
        Instant shipped = order.timeline().stream()
                .filter(c -> c.to() == EOrderStatus.SHIPPED && c.from() != EOrderStatus.DISPUTED)
                .map(OrderStatusChange::at).reduce((first, last) -> last)
                .orElse(order.getCreatedAt()).toInstant();
        return shipped.plus(Duration.ofDays(order.getDeliveryOption() == null ? DEFAULT_PROMISE_DAYS
                : order.getDeliveryOption().estimatedDays()));
    }

    private static Optional<String> unless(boolean allowed, String why) {
        return allowed ? Optional.empty() : Optional.of(why);
    }
}
