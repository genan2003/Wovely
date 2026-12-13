package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.repository.OrderTimerStore;
import com.wovely.wovely.support.Orders;

/** PLAN.md 10.3 — which orders the timers act on, and when. The Mongo queries are covered by {@code OrderTimersIT}. */
@ExtendWith(MockitoExtension.class)
class OrderTimerServiceTest {

    static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    static final Date TWO_DAYS_AGO = Date.from(Instant.parse("2026-12-11T12:00:00Z"));
    static final Date THIRTY_DAYS_AGO = Date.from(Instant.parse("2026-11-13T12:00:00Z"));

    @Mock OrderTimerStore store;
    @Mock OrderService orders;
    OrderTimerService timers;

    @BeforeEach
    void setUp() {
        timers = new OrderTimerService(store, orders, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofHours(48));
    }

    private Order stillDue(String id, EOrderStatus status, Date cutoff) {
        Order order = Orders.order(id, "buyer-1", "seller-1", status);
        when(store.stillDue(id, status, cutoff)).thenReturn(Optional.of(order));
        return order;
    }

    @Test
    void cancelsOrdersTheSellerDidNotConfirmWithin48Hours() {
        when(store.findDue(EOrderStatus.PENDING, TWO_DAYS_AGO)).thenReturn(List.of("o-1"));
        Order stale = stillDue("o-1", EOrderStatus.PENDING, TWO_DAYS_AGO);

        timers.cancelUnconfirmed();

        verify(orders).applyTimer(stale, EOrderStatus.CANCELLED, "Not confirmed by the seller within 48 hours");
    }

    /** .env.example suggests PT2M for demos. */
    @Test
    void aShortExpiryIsNamedInMinutes() {
        timers = new OrderTimerService(store, orders, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(2));
        Date cutoff = Date.from(NOW.minus(Duration.ofMinutes(2)));
        when(store.findDue(EOrderStatus.PENDING, cutoff)).thenReturn(List.of("o-1"));
        Order stale = stillDue("o-1", EOrderStatus.PENDING, cutoff);

        timers.cancelUnconfirmed();

        verify(orders).applyTimer(stale, EOrderStatus.CANCELLED, "Not confirmed by the seller within 2 minutes");
    }

    @Test
    void completesDeliveredOrdersOnceTheReturnWindowHasClosed() {
        when(store.findDue(EOrderStatus.DELIVERED, THIRTY_DAYS_AGO)).thenReturn(List.of("o-1"));
        when(store.hasOpenReturn(eq("o-1"), any())).thenReturn(false);
        Order delivered = stillDue("o-1", EOrderStatus.DELIVERED, THIRTY_DAYS_AGO);

        timers.completeDelivered();

        verify(orders).applyTimer(delivered, EOrderStatus.COMPLETED, "The 30-day return window has closed");
    }

    @Test
    void anOpenReturnKeepsTheMoneyInEscrow() {
        when(store.findDue(EOrderStatus.DELIVERED, THIRTY_DAYS_AGO)).thenReturn(List.of("o-1"));
        stillDue("o-1", EOrderStatus.DELIVERED, THIRTY_DAYS_AGO);
        when(store.hasOpenReturn(eq("o-1"), any())).thenReturn(true);

        timers.completeDelivered();

        verifyNoInteractions(orders);
    }

    @Test
    void anOrderThatChangedSinceTheSearchIsLeftAlone() {
        when(store.findDue(EOrderStatus.PENDING, TWO_DAYS_AGO)).thenReturn(List.of("o-1"));
        when(store.stillDue(eq("o-1"), any(), any())).thenReturn(Optional.empty()); // e.g. just confirmed

        timers.cancelUnconfirmed();

        verifyNoInteractions(orders);
    }

    /** Somebody changed it between our read and our write: their change stands, and nothing of ours happened. */
    @Test
    void losingAgainstAPersonIsNotAnError() {
        when(store.findDue(EOrderStatus.PENDING, TWO_DAYS_AGO)).thenReturn(List.of("o-1"));
        Order order = stillDue("o-1", EOrderStatus.PENDING, TWO_DAYS_AGO);
        doThrow(new org.springframework.dao.OptimisticLockingFailureException("changed")).when(orders)
            .applyTimer(eq(order), any(), any());

        assertThatCode(timers::cancelUnconfirmed).doesNotThrowAnyException();
    }

    @Test
    void oneFailingOrderDoesNotStopTheOthers() {
        when(store.findDue(EOrderStatus.PENDING, TWO_DAYS_AGO)).thenReturn(List.of("o-1", "o-2"));
        Order bad = stillDue("o-1", EOrderStatus.PENDING, TWO_DAYS_AGO);
        Order good = stillDue("o-2", EOrderStatus.PENDING, TWO_DAYS_AGO);
        doThrow(new IllegalStateException("wallet down")).when(orders).applyTimer(eq(bad), any(), any());

        assertThatCode(timers::cancelUnconfirmed).doesNotThrowAnyException();

        verify(orders).applyTimer(eq(good), eq(EOrderStatus.CANCELLED), any());
    }
}
