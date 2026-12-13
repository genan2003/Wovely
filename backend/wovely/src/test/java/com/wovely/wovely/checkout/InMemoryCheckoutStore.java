package com.wovely.wovely.checkout;

import java.time.Clock;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.test.util.ReflectionTestUtils;

import com.wovely.wovely.checkout.Checkout.State;
import com.wovely.wovely.models.Order;

/** For tests without MongoDB: the same state rules, one checkout at a time. The real store is tested in CheckoutSagaIT. */
public class InMemoryCheckoutStore extends CheckoutStore {

    private final Map<String, Checkout> all = new HashMap<>();

    public InMemoryCheckoutStore() {
        super(null, Clock.systemUTC());
    }

    @Override
    public Checkout start(Order order, List<Checkout.Line> lines) {
        Checkout c = Checkout.start(order.getId(), order.getSellerId(), lines, null, new Date());
        all.put(c.getId(), c);
        return c;
    }

    @Override
    public Optional<Checkout> reserving(String id, int index) {
        return change(id, EnumSet.of(State.RESERVING), State.RESERVING, "linesTried", index + 1);
    }

    @Override
    public Optional<Checkout> holding(String id) {
        return change(id, EnumSet.of(State.RESERVING), State.HOLDING, "holdTried", true);
    }

    @Override
    public Optional<Checkout> confirming(String id) {
        return change(id, EnumSet.of(State.HOLDING), State.CONFIRMING, "touchedAt", new Date());
    }

    @Override
    public Optional<Checkout> compensating(String id) {
        return change(id, EnumSet.of(State.RESERVING, State.HOLDING, State.COMPENSATING), State.COMPENSATING, "touchedAt",
                new Date());
    }

    @Override
    public boolean isFailed(String id) {
        return all.get(id).getState() == State.FAILED;
    }

    @Override
    public void finish(String id, State end) {
        ReflectionTestUtils.setField(all.get(id), "state", end);
    }

    private Optional<Checkout> change(String id, Set<State> from, State to, String field, Object value) {
        Checkout c = all.get(id);
        if (!from.contains(c.getState())) {
            return Optional.empty();
        }
        ReflectionTestUtils.setField(c, "state", to);
        ReflectionTestUtils.setField(c, field, value);
        return Optional.of(c);
    }
}
