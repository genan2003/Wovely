package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.checkout.Checkout;
import com.wovely.wovely.checkout.Checkout.State;
import com.wovely.wovely.checkout.CheckoutRecoveryJob;
import com.wovely.wovely.checkout.CheckoutSaga;
import com.wovely.wovely.checkout.CheckoutStore;
import com.wovely.wovely.clients.InventoryClient;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderItem;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;

/**
 * PLAN.md 8.4 — whatever goes wrong during a checkout, it ends as one paid order or as nothing: stock and money are
 * checked, not calls. A {@link Crash} is core dying at that point: nothing after it runs, not even error handling.
 */
class CheckoutSagaIT extends AbstractMongoIT {

    /** Not a RuntimeException on purpose: the saga must not get a chance to clean up. */
    static final class Crash extends Error {
    }

    private static final long TOTAL = 4000;

    @Autowired CheckoutSaga saga;
    @Autowired CheckoutRecoveryJob recovery;
    @MockitoSpyBean CheckoutStore store;
    @MockitoSpyBean OrderRepository orders;
    @MockitoSpyBean FakePayments payments;
    @MockitoBean InventoryClient inventory;
    @Autowired MongoTemplate mongo;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();
    private final String basket = "p-" + UUID.randomUUID();
    private final String rug = "p-" + UUID.randomUUID();
    private final Map<String, Integer> stock = new HashMap<>(Map.of(basket, 5, rug, 5));
    private final Map<String, Integer> reserved = new HashMap<>();
    private final Set<String> undone = new HashSet<>();

    /** Inventory with its real rules (PLAN.md 8.4 step 2): repeats count once, an undo blocks a late reservation. */
    @BeforeEach
    void inventoryWithMemory() {
        doAnswer(i -> take(i.getArgument(1), i.getArgument(2), i.getArgument(3)))
                .when(inventory).reserve(anyString(), anyString(), anyInt(), anyString());
        doAnswer(i -> giveBack(i.getArgument(1), i.getArgument(2))).when(inventory).undo(anyString(), anyString(), anyString());
        payments.give(buyer, 10_000);
    }

    private synchronized Object take(String product, int quantity, String operation) {
        if (undone.contains(operation)) {
            throw ApiException.conflict("This reservation was undone");
        }
        if (!reserved.containsKey(operation)) {
            if (stock.get(product) < quantity) {
                throw ApiException.conflict("Insufficient stock for product " + product);
            }
            stock.merge(product, -quantity, Integer::sum);
            reserved.put(operation, quantity);
        }
        return null;
    }

    private synchronized Object giveBack(String product, String operation) {
        if (undone.add(operation) && reserved.containsKey(operation)) {
            stock.merge(product, reserved.get(operation), Integer::sum);
        }
        return null;
    }

    private Order draft() {
        Order o = new Order();
        o.setId(new ObjectId().toHexString());
        o.setOrderNumber("ORD-" + o.getId());
        o.setBuyerId(buyer);
        o.setSellerId(seller);
        o.setItems(new OrderItem[] { new OrderItem(basket, "Basket", 2, 1000L, ""), new OrderItem(rug, "Rug", 1, 1000L, "") });
        o.setDeliveryFeeCents(1000L);
        o.recomputeTotal();
        o.setStatus(EOrderStatus.PENDING);
        o.recordStatusChange(new OrderStatusChange(null, EOrderStatus.PENDING, new Date(), "BUYER", buyer, null));
        return o;
    }

    private Order place(Order draft) {
        return saga.place(draft, phase -> { });
    }

    private void assertNothingHappened(Order o) {
        assertThat(orders.existsById(o.getId())).as("no order").isFalse();
        assertThat(stock).containsEntry(basket, 5).containsEntry(rug, 5);
        assertThat(payments.balance(buyer)).isEqualTo(10_000);
        assertThat(state(o)).isEqualTo(State.FAILED);
    }

    private void assertPlacedOnce(Order o) {
        Order placed = mongo.findById(o.getId(), Order.class);
        assertThat(placed).isNotNull();
        assertThat(placed.getStatus()).isEqualTo(EOrderStatus.PENDING);
        assertThat(placed.getPaidCents()).isEqualTo(TOTAL);
        assertThat(placed.getStatusHistory()).hasSize(1);
        assertThat(stock).containsEntry(basket, 3).containsEntry(rug, 4);
        assertThat(payments.balance(buyer)).isEqualTo(10_000 - TOTAL);
        assertThat(state(o)).isEqualTo(State.DONE);
    }

    private State state(Order o) {
        return mongo.findById(o.getId(), Checkout.class).getState();
    }

    /** Time passes: the checkout looks abandoned. Then the job runs. */
    private void recoverLater(Order o) {
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())),
                new Update().set("touchedAt", Date.from(Instant.now().minus(Duration.ofMinutes(5)))), Checkout.class);
        recovery.recover();
    }

    private static void fails(HttpStatus status, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(status));
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "unavailable");
    }

    // ------------------------------------------------------------------ answers

    @Test
    void aCheckoutReservesHoldsAndPlacesThePaidOrder() {
        Order o = draft();
        assertThat(place(o).getId()).isEqualTo(o.getId());
        assertPlacedOnce(o);
        Checkout done = mongo.findById(o.getId(), Checkout.class);
        assertThat(done.getDraft()).as("no second copy of the address is kept").isNull();
        assertThat(done.getFinishedAt()).isNotNull();
    }

    @Test
    void theOrderAppearsOnlyOnceTheMoneyIsHeld() {
        Order o = draft();
        doAnswer(i -> {
            assertThat(orders.existsById(o.getId())).as("nobody can see an unpaid order").isFalse();
            return i.callRealMethod();
        }).when(payments).hold(any(), any(), any(), any(), anyLong());
        place(o);
        assertPlacedOnce(o);
    }

    @Test
    void notEnoughStockOfTheSecondItemGivesTheFirstBack() {
        stock.put(rug, 0);
        Order o = draft();
        fails(HttpStatus.CONFLICT, () -> place(o));
        stock.put(rug, 5);
        assertNothingHappened(o);
    }

    @Test
    void notEnoughMoneyGivesTheStockBack() {
        payments.give(buyer, -9000);
        Order o = draft();
        fails(HttpStatus.CONFLICT, () -> place(o));
        payments.give(buyer, 9000);
        assertNothingHappened(o);
    }

    // ------------------------------------------------------------------ lost answers

    @Test
    void aReservationWhoseAnswerIsLostIsUndone() {
        doAnswer(i -> {
            take(i.getArgument(1), i.getArgument(2), i.getArgument(3));
            throw unavailable();
        }).when(inventory).reserve(anyString(), anyString(), anyInt(), anyString());
        Order o = draft();
        fails(HttpStatus.SERVICE_UNAVAILABLE, () -> place(o));
        assertNothingHappened(o);
    }

    @Test
    void aHoldWhoseAnswerIsLostIsVoided() {
        doAnswer(i -> {
            i.callRealMethod();
            throw unavailable();
        }).when(payments).hold(any(), any(), any(), any(), anyLong());
        Order o = draft();
        fails(HttpStatus.SERVICE_UNAVAILABLE, () -> place(o));
        assertNothingHappened(o);
    }

    @Test
    void cleaningUpIsRepeatedUntilBothServicesHaveAccepted() {
        doAnswer(i -> {
            i.callRealMethod();
            throw unavailable();
        }).when(payments).hold(any(), any(), any(), any(), anyLong());
        doThrow(unavailable()).when(payments).voidHold(any());
        Order o = draft();
        fails(HttpStatus.SERVICE_UNAVAILABLE, () -> place(o));
        assertThat(state(o)).isEqualTo(State.COMPENSATING);
        recoverLater(o);
        assertThat(state(o)).as("payments is still down").isEqualTo(State.COMPENSATING);
        reset(payments);
        recoverLater(o);
        assertNothingHappened(o);
    }

    @Test
    void anOrderThatCannotBeStoredIsFinishedLaterAndTheBuyerIsNotToldItFailed() {
        doThrow(new DataAccessResourceFailureException("mongo")).when(orders).insert(any(Order.class));
        Order o = draft();
        fails(HttpStatus.GATEWAY_TIMEOUT, () -> place(o)); // 504: "may have gone through", keeps the idempotency key
        assertThat(state(o)).isEqualTo(State.CONFIRMING);
        reset(orders);
        recoverLater(o);
        assertPlacedOnce(o);
        recoverLater(o);
        assertPlacedOnce(o);
    }

    /** MongoDB took the step to CONFIRMING but its answer got lost; recovery will place the order. */
    @Test
    void theBuyerIsNeverToldNotPlacedWhenTheOrderMayStillCome() {
        doAnswer(i -> {
            i.callRealMethod();
            throw new DataAccessResourceFailureException("answer lost");
        }).when(store).confirming(any());
        Order o = draft();
        fails(HttpStatus.GATEWAY_TIMEOUT, () -> place(o));
        recoverLater(o);
        assertPlacedOnce(o);
    }

    @Test
    void evenWhenNobodyCanTellHowFarItGot() {
        doThrow(new DataAccessResourceFailureException("mongo away")).when(store).confirming(any());
        doThrow(new DataAccessResourceFailureException("mongo away")).when(store).compensating(any());
        Order o = draft();
        fails(HttpStatus.GATEWAY_TIMEOUT, () -> place(o));
        reset(store);
        recoverLater(o);
        assertNothingHappened(o);
    }

    // ------------------------------------------------------------------ core dies

    enum DiesAt { FIRST_RESERVATION, AFTER_RESERVING, SECOND_RESERVATION, BEFORE_HOLD, AFTER_HOLD }

    @ParameterizedTest
    @EnumSource(DiesAt.class)
    void dyingBeforeTheMoneyIsConfirmedLeavesNothingBehind(DiesAt when) {
        switch (when) {
            case FIRST_RESERVATION -> doThrow(new Crash()).when(inventory).reserve(any(), contains(basket), anyInt(), any());
            case AFTER_RESERVING -> doAnswer(i -> {
                take(i.getArgument(1), i.getArgument(2), i.getArgument(3));
                throw new Crash();
            }).when(inventory).reserve(any(), contains(basket), anyInt(), any());
            case SECOND_RESERVATION -> doThrow(new Crash()).when(inventory).reserve(any(), contains(rug), anyInt(), any());
            case BEFORE_HOLD -> doThrow(new Crash()).when(payments).hold(any(), any(), any(), any(), anyLong());
            case AFTER_HOLD -> doAnswer(i -> {
                i.callRealMethod();
                throw new Crash();
            }).when(payments).hold(any(), any(), any(), any(), anyLong());
        }
        Order o = draft();
        assertThatThrownBy(() -> place(o)).isInstanceOf(Crash.class);
        recoverLater(o);
        assertNothingHappened(o);
    }

    @Test
    void dyingBeforeTheOrderIsStoredStillPlacesIt() {
        doThrow(new Crash()).when(orders).insert(any(Order.class));
        Order o = draft();
        assertThatThrownBy(() -> place(o)).isInstanceOf(Crash.class);
        reset(orders);
        recoverLater(o);
        assertPlacedOnce(o);
    }

    @Test
    void dyingRightAfterTheOrderIsStoredDoesNotPlaceItTwiceOrResetIt() {
        doThrow(new Crash()).when(store).finish(any(), any());
        Order o = draft();
        assertThatThrownBy(() -> place(o)).isInstanceOf(Crash.class);
        reset(store);
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())), new Update().set("admin_notes", "seen"), Order.class);
        recoverLater(o);
        assertPlacedOnce(o);
        assertThat(mongo.findById(o.getId(), Order.class).getAdminNotes()).as("the stored order is left alone").isEqualTo("seen");
    }

    // ------------------------------------------------------------------ two at once

    @Test
    void theJobLeavesRunningCheckoutsAlone() {
        doAnswer(i -> {
            recovery.recover(); // the job happens to run in the middle of this checkout
            return take(i.getArgument(1), i.getArgument(2), i.getArgument(3));
        }).when(inventory).reserve(anyString(), anyString(), anyInt(), anyString());
        Order o = draft();
        place(o);
        assertPlacedOnce(o);
    }

    /** This checkout was so slow that the job already gave it up: it must notice and not place the order. */
    @Test
    void aCheckoutThatWasGivenUpDoesNotPlaceTheOrder() {
        Order o = draft();
        doAnswer(i -> {
            i.callRealMethod();
            recoverLater(o);
            return null;
        }).when(payments).hold(any(), any(), any(), any(), anyLong());
        fails(HttpStatus.SERVICE_UNAVAILABLE, () -> place(o));
        assertNothingHappened(o);
    }

    @Test
    void oneBrokenCheckoutDoesNotStopTheJob() {
        Order stuck = draft();
        Order other = draft();
        doThrow(new Crash()).when(payments).hold(any(), any(), any(), any(), anyLong());
        assertThatThrownBy(() -> place(stuck)).isInstanceOf(Crash.class);
        assertThatThrownBy(() -> place(other)).isInstanceOf(Crash.class);
        reset(payments);
        doThrow(new IllegalStateException("bug")).when(payments).voidHold(stuck.getId());
        for (Order o : List.of(stuck, other)) {
            mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())),
                    new Update().set("touchedAt", new Date(0)), Checkout.class);
        }
        assertThatCode(() -> recovery.recover()).doesNotThrowAnyException();
        assertThat(state(stuck)).isEqualTo(State.COMPENSATING);
        assertThat(state(other)).isEqualTo(State.FAILED);
    }

    // ------------------------------------------------------------------ metrics

    /** What the CheckoutStuck alert watches: recovery takes minutes, so ten of them mean it isn't working. */
    @Test
    void checkoutsThatStayUnfinishedForTenMinutesAreCounted() {
        double before = meters.get("wovely.checkout.stuck").gauge().value();
        doThrow(new Crash()).when(payments).hold(any(), any(), any(), any(), anyLong());
        Order o = draft();
        assertThatThrownBy(() -> place(o)).isInstanceOf(Crash.class);
        assertThat(meters.get("wovely.checkout.stuck").gauge().value()).as("only just started").isEqualTo(before);
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())),
                new Update().set("createdAt", Date.from(Instant.now().minus(Duration.ofMinutes(11)))), Checkout.class);
        assertThat(meters.get("wovely.checkout.stuck").gauge().value()).isEqualTo(before + 1);
        recoverLater(o);
        assertThat(meters.get("wovely.checkout.stuck").gauge().value()).isEqualTo(before);
    }
}
