package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.wovely.wovely.models.Dispute;
import com.wovely.wovely.models.EDeliveryOption;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.support.Orders;

/** PLAN.md 9.2 — when a buyer can dispute an order: every limit, one minute before and after it. */
class DisputeRulesTest {

    static final Instant NOW = Instant.parse("2026-12-14T12:00:00Z");
    static final Duration MINUTE = Duration.ofMinutes(1);

    Order order;

    @BeforeEach
    void shippedOrder() {
        order = Orders.order("o-1", "buyer-1", "seller-1", EOrderStatus.SHIPPED);
        order.setDeliveryOption(EDeliveryOption.BICYCLE); // promised within 2 days
    }

    private void shipped(Duration ago) {
        order.setStatusHistory(List.of(change(EOrderStatus.PROCESSING, EOrderStatus.SHIPPED, ago)));
    }

    private static OrderStatusChange change(EOrderStatus from, EOrderStatus to, Duration ago) {
        return new OrderStatusChange(from, to, Date.from(NOW.minus(ago)), "SELLER", "seller-1", null);
    }

    private void delivered(Duration ago) {
        order.setStatus(EOrderStatus.DELIVERED);
        order.setDeliveredAt(Date.from(NOW.minus(ago)));
    }

    private static ReturnRequest returned(String status, Duration decidedAgo) {
        ReturnRequest r = new ReturnRequest();
        r.setOrderId("o-1");
        r.setStatus(status);
        r.setDecidedAt(decidedAgo == null ? null : Date.from(NOW.minus(decidedAgo)));
        return r;
    }

    private boolean can(EDisputeReason reason, ReturnRequest... returns) {
        return DisputeRules.refusal(order, reason, List.of(returns), NOW).isEmpty();
    }

    @Test
    void aMissingParcelCanBeReportedOnceThePromisedDaysAreOver() {
        shipped(Duration.ofDays(2).minus(MINUTE));
        assertThat(can(EDisputeReason.NOT_RECEIVED)).isFalse();
        assertThat(DisputeRules.openableFrom(order, List.of(), NOW)).isEqualTo(NOW.plus(MINUTE));
        shipped(Duration.ofDays(2).plus(MINUTE));
        assertThat(can(EDisputeReason.NOT_RECEIVED)).isTrue();
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED)).as("nobody has seen it yet").isFalse();
        assertThat(DisputeRules.openableReasons(order, List.of(), NOW)).containsExactly(EDisputeReason.NOT_RECEIVED);
        shipped(Duration.ofDays(400));
        assertThat(can(EDisputeReason.NOT_RECEIVED)).as("no end while it is under way").isTrue();
    }

    @Test
    void theSellerCannotMoveThatDate() {
        shipped(Duration.ofDays(3));
        order.setEstimatedDeliveryDays(365);
        assertThat(can(EDisputeReason.NOT_RECEIVED)).isTrue();
    }

    @Test
    void aWithdrawnDisputeDoesNotCountAsShippingAgain() {
        order.setStatusHistory(List.of(change(EOrderStatus.PROCESSING, EOrderStatus.SHIPPED, Duration.ofDays(9)),
                change(EOrderStatus.SHIPPED, EOrderStatus.DISPUTED, Duration.ofDays(2)),
                change(EOrderStatus.DISPUTED, EOrderStatus.SHIPPED, Duration.ofHours(1))));
        assertThat(can(EDisputeReason.NOT_RECEIVED)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = EDisputeReason.class, names = { "NOT_RECEIVED", "NOT_AS_DESCRIBED" })
    void afterDeliveryThereAreThirtyDays(EDisputeReason reason) {
        delivered(Duration.ZERO);
        assertThat(can(reason)).as("at once: the seller may have marked it delivered").isTrue();
        delivered(Duration.ofDays(30).minus(MINUTE));
        assertThat(can(reason)).isTrue();
        delivered(Duration.ofDays(30).plus(MINUTE));
        assertThat(can(reason)).isFalse();
        assertThat(DisputeRules.openableFrom(order, List.of(), NOW)).as("never again").isNull();
    }

    @Test
    void aCompletedOrderWasReceivedButMayBeWrong() {
        delivered(Duration.ofDays(3));
        order.setStatus(EOrderStatus.COMPLETED);
        assertThat(can(EDisputeReason.NOT_RECEIVED)).isFalse();
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED)).isTrue();
    }

    @Test
    void aDeniedReturnCanBeAppealedForAWeekEvenAfterTheThirtyDays() {
        delivered(Duration.ofDays(10));
        assertThat(can(EDisputeReason.RETURN_DENIED)).as("nothing was denied").isFalse();
        assertThat(can(EDisputeReason.RETURN_DENIED, returned("REFUNDED", Duration.ofDays(1)))).isFalse();
        assertThat(can(EDisputeReason.RETURN_DENIED, returned("DENIED", Duration.ofDays(9)))).as("30 days still run").isTrue();

        delivered(Duration.ofDays(36));
        assertThat(can(EDisputeReason.RETURN_DENIED, returned("DENIED", Duration.ofDays(7).minus(MINUTE)))).isTrue();
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED, returned("DENIED", Duration.ofDays(1)))).isFalse();
        assertThat(can(EDisputeReason.RETURN_DENIED, returned("DENIED", Duration.ofDays(7).plus(MINUTE)))).isFalse();
        assertThat(can(EDisputeReason.RETURN_DENIED, returned("DENIED", null))).as("denied before dates were kept").isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = EOrderStatus.class, names = { "SHIPPED", "DELIVERED", "COMPLETED" }, mode = EnumSource.Mode.EXCLUDE)
    void otherOrdersCannotBeDisputed(EOrderStatus status) {
        shipped(Duration.ofDays(9));
        order.setStatus(status);
        for (EDisputeReason reason : EDisputeReason.values()) {
            assertThat(can(reason)).as("%s %s", status, reason).isFalse();
        }
        assertThat(DisputeRules.openableFrom(order, List.of(), NOW)).isNull();
        assertThat(DisputeRules.openableReasons(order, List.of(), NOW)).isEmpty();
    }

    @Test
    void notWithoutPaymentNorWhileAReturnIsRunning() {
        delivered(Duration.ofDays(1));
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED, returned("INSPECTION", null))).isFalse();
        order.setPaidCents(null);
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(EDisputeState.class)
    void aDecisionIsFinalAWithdrawalIsNot(EDisputeState state) {
        delivered(Duration.ofDays(1));
        Dispute d = new Dispute();
        d.setState(state);
        order.setDispute(d);
        assertThat(can(EDisputeReason.NOT_AS_DESCRIBED)).isEqualTo(state == EDisputeState.WITHDRAWN);
    }
}
