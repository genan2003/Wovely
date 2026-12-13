package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.InventoryClient;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.payload.request.CreateOrderRequest;
import com.wovely.wovely.payload.request.UpdateOrderRequest;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.services.OrderHoldService;
import com.wovely.wovely.services.OrderService;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;
import com.wovely.wovely.support.Orders;

/** PLAN.md 8.4 — an order's money and stock follow what was saved: all of it, once, and nothing that wasn't saved. */
class OrderSettlementIT extends AbstractMongoIT {

    @Autowired OrderService service;
    @Autowired OrderHoldService holds;
    @Autowired MongoTemplate mongo;
    @MockitoSpyBean OrderRepository orders;
    @MockitoSpyBean FakePayments payments;
    @MockitoBean InventoryClient inventory;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();

    private Order paid(EOrderStatus status) {
        Order o = Orders.order(null, buyer, seller, status); // p-1 × 2 @ 10.00
        o.setOrderNumber("ORD-" + UUID.randomUUID());
        o = orders.save(o);
        payments.paid(o.getId(), buyer, seller, 2000);
        return o;
    }

    private static void soon(org.awaitility.core.ThrowingRunnable check) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(check);
    }

    private static UpdateOrderRequest quantity(int n) {
        UpdateOrderRequest r = new UpdateOrderRequest();
        r.setItems(List.of(new CreateOrderRequest.Item("p-1", n)));
        return r;
    }

    private Order reload(Order o) {
        return mongo.findById(o.getId(), Order.class);
    }

    @Test
    void cancellingRefundsAndRestocksWithoutCallingAnybody() {
        Order o = paid(EOrderStatus.PENDING);
        service.updateOrderStatus(o.getId(), EOrderStatus.CANCELLED, "no", null, Actor.BUYER);
        soon(() -> {
            assertThat(payments.balance(buyer)).isEqualTo(2000);
            assertThat(payments.stockReleases("cancel:" + o.getId())).isNotEmpty();
        });
        verify(inventory, never()).release(any(), any(), anyInt());
    }

    /** Buyer cancels while the seller confirms: the save that comes second fails, and so does everything it wanted. */
    @Test
    void theLoserOfTwoChangesHasNoEffect() throws Exception {
        Order o = paid(EOrderStatus.PENDING);
        doAnswer(inv -> { // the seller confirms between the buyer's read and write
            Order read = mongo.findById(o.getId(), Order.class);
            mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())),
                    new Update().set("status", EOrderStatus.CONFIRMED), Order.class);
            return java.util.Optional.of(read);
        }).when(orders).findById(o.getId());

        assertThatThrownBy(() -> service.updateOrderStatus(o.getId(), EOrderStatus.CANCELLED, "no", null, Actor.BUYER))
            .isInstanceOf(OptimisticLockingFailureException.class);

        Thread.sleep(1500); // three rounds of the relay: nothing may come
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.CONFIRMED);
        assertThat(reload(o).getOutbox()).isEmpty();
        assertThat(payments.balance(buyer)).isZero();
        assertThat(payments.stockReleases("cancel:" + o.getId())).isEmpty();
    }

    // ------------------------------------------------------------------ seller edits

    @Test
    void anEditChargesOrReturnsTheDifference() {
        Order o = paid(EOrderStatus.PENDING);
        payments.give(buyer, 1500);
        service.updateOrderPreProcessing(o.getId(), quantity(3));
        assertThat(payments.balance(buyer)).isEqualTo(500);
        assertThat(reload(o).getPaidCents()).isEqualTo(3000);
        assertThat(reload(o).getEditPendingSince()).isNull();
        service.updateOrderPreProcessing(o.getId(), quantity(1));
        assertThat(payments.balance(buyer)).isEqualTo(2500);
        assertThat(reload(o).getPaidCents()).isEqualTo(1000);
    }

    @Test
    void anEditTheBuyerCannotPayChangesNothing() {
        Order o = paid(EOrderStatus.PENDING);
        assertThatThrownBy(() -> service.updateOrderPreProcessing(o.getId(), quantity(3))).hasMessageContaining("Insufficient");
        assertThat(reload(o).getTotalCents()).isEqualTo(2000);
        verify(inventory).reserve(seller, "p-1", 1);
        verify(inventory).release(seller, "p-1", 1);
    }

    /** The money moved, then the answer (or core) was lost: the hold goes back to what the saved order says. */
    @Test
    void anInterruptedEditIsRepaired() {
        Order o = paid(EOrderStatus.PENDING);
        payments.give(buyer, 1000);
        doAnswer(inv -> {
            inv.callRealMethod();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "answer lost");
        }).when(payments).changeHold(anyString(), anyString(), anyLong());
        assertThatThrownBy(() -> service.updateOrderPreProcessing(o.getId(), quantity(3))).hasMessage("answer lost");
        assertThat(payments.balance(buyer)).isZero();
        reset(payments);

        holds.repair();
        assertThat(payments.balance(buyer)).as("too recent: the edit may still be running").isZero();
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())),
                new Update().set("editPendingSince", Date.from(Instant.now().minus(Duration.ofMinutes(5)))), Order.class);
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "down")).when(payments).changeHold(any(), any(), anyLong());
        holds.repair();
        assertThat(reload(o).getEditPendingSince()).as("payments is down: try again later").isNotNull();
        reset(payments);
        holds.repair();
        assertThat(payments.balance(buyer)).isEqualTo(1000);
        assertThat(reload(o).getEditPendingSince()).isNull();
    }
}
