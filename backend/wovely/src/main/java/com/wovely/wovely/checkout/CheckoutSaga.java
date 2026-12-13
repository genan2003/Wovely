package com.wovely.wovely.checkout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.checkout.Checkout.State;
import com.wovely.wovely.clients.InventoryClient;
import com.wovely.wovely.clients.PaymentsClient;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderItem;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.services.CheckoutMetrics.Phase;

/**
 * Places an order across three services (PLAN.md 8.4, ADR 0010): reserve the stock, hold the money, store the order.
 * Each step is noted before it is taken, so whatever fails, and wherever core dies, {@link CheckoutRecoveryJob} can bring
 * the checkout to one of two ends: a paid order, or nothing.
 *
 * <p>The order is stored last. Sellers, queries and notifications therefore never see one that isn't paid.
 */
@Service
public class CheckoutSaga {

    private static final Logger log = LoggerFactory.getLogger(CheckoutSaga.class);

    private final CheckoutStore store;
    private final InventoryClient inventory;
    private final PaymentsClient payments;
    private final OrderRepository orders;

    public CheckoutSaga(CheckoutStore store, InventoryClient inventory, PaymentsClient payments, OrderRepository orders) {
        this.store = store;
        this.inventory = inventory;
        this.payments = payments;
        this.orders = orders;
    }

    /**
     * @param order    complete, with id, total and first timeline entry, but not stored
     * @param progress told when a phase begins
     * @throws ApiException 409 no stock or money; 503 a service didn't answer, nothing was placed; 504 it will be placed,
     *                      but not yet
     */
    public Order place(Order order, Consumer<Phase> progress) {
        order.setPaidCents(order.getTotalCents());
        Checkout checkout = store.start(order, lines(order));
        String id = checkout.getId();
        boolean held = false;
        try {
            progress.accept(Phase.RESERVING_STOCK);
            for (int i = 0; i < checkout.getLines().size(); i++) {
                store.reserving(id, i).orElseThrow(CheckoutSaga::givenUp);
                Checkout.Line line = checkout.getLines().get(i);
                inventory.reserve(checkout.getSellerId(), line.productId(), line.quantity(), checkout.operationId(line));
            }
            progress.accept(Phase.PAYING);
            store.holding(id).orElseThrow(CheckoutSaga::givenUp);
            payments.hold(id, order.getOrderNumber(), order.getBuyerId(), order.getSellerId(), order.getTotalCents());
            held = true;
            store.confirming(id).orElseThrow(CheckoutSaga::givenUp);
        } catch (RuntimeException e) {
            boolean undone = undo(id);
            if (held && !undone) {
                throw stillConfirming(); // it may be CONFIRMING already, only the answer got lost: don't say "not placed"
            }
            throw e;
        }
        try {
            return confirm(id, order);
        } catch (RuntimeException e) {
            log.error("Order {} is paid but could not be stored yet; recovery will finish it", id, e);
            throw stillConfirming();
        }
    }

    /** Brings an abandoned checkout to its end. Can be repeated. */
    void recover(Checkout c) {
        if (c.getState() == State.CONFIRMING) {
            confirm(c.getId(), store.orderOf(c));
            log.info("Checkout {} finished: the order is placed", c.getId());
        } else {
            store.compensating(c.getId()).ifPresent(this::compensate);
        }
    }

    private Order confirm(String id, Order order) {
        Order placed = order;
        try {
            placed = orders.insert(order);
        } catch (DuplicateKeyException alreadyThere) {
            log.info("Order {} was stored before", id); // and may have changed since: leave it alone
        }
        try {
            store.finish(id, State.DONE);
        } catch (RuntimeException e) {
            log.warn("Order {} is placed, but its checkout is still open; recovery will close it", id, e);
        }
        return placed;
    }

    /** @return whether it is certain that this checkout ends without an order; cleaning up may still take longer */
    private boolean undo(String id) {
        Optional<Checkout> undoing;
        try {
            undoing = store.compensating(id);
            if (undoing.isEmpty()) {
                return store.isFailed(id); // recovery was faster, or the money is confirmed
            }
        } catch (RuntimeException e) {
            log.warn("Checkout {} could not be marked for undoing; recovery will decide it: {}", id, e.getMessage());
            return false;
        }
        try {
            compensate(undoing.get());
        } catch (RuntimeException e) {
            log.warn("Checkout {} could not be undone yet; recovery will repeat it: {}", id, e.getMessage());
        }
        return true;
    }

    private void compensate(Checkout c) {
        if (c.isHoldTried()) {
            payments.voidHold(c.getId());
        }
        for (Checkout.Line line : c.getLines().subList(0, c.getLinesTried())) {
            inventory.undo(c.getSellerId(), line.productId(), c.operationId(line));
        }
        store.finish(c.getId(), State.FAILED);
    }

    /** One line per product: the same product twice in a cart is one reservation. */
    private static List<Checkout.Line> lines(Order order) {
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            quantities.merge(item.getProductId(), item.getQuantity(), Math::addExact);
        }
        List<Checkout.Line> lines = new ArrayList<>();
        quantities.forEach((product, quantity) -> lines.add(new Checkout.Line(product, quantity)));
        return lines;
    }

    private static ApiException givenUp() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Checkout took too long and was cancelled. Nothing was charged");
    }

    private static ApiException stillConfirming() {
        return new ApiException(HttpStatus.GATEWAY_TIMEOUT,
                "Your order is still being confirmed. Check your orders in a minute before trying again");
    }
}
