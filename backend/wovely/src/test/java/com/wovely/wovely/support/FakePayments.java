package com.wovely.wovely.support;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.SettlementRequested;
import com.wovely.common.events.StockReleaseRequested;
import com.wovely.wovely.clients.PaymentsClient;

import tools.jackson.databind.json.JsonMapper;

/**
 * The payments service as core sees it, in memory: direct calls, plus the settlement messages core sends over the real
 * broker. Follows the real ledger's rules (one run per key, void beats a late hold). It also collects stock releases.
 * State is shared by every Spring context of the JVM, because they all listen to the same queues.
 */
@Primary
public class FakePayments extends PaymentsClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Object LOCK = new Object();
    private static final Map<String, Long> BALANCES = new HashMap<>();
    private static final Map<String, Payment> ORDERS = new HashMap<>();
    private static final Set<String> KEYS = new HashSet<>();
    private static final List<StockReleaseRequested> STOCK_RELEASES = new ArrayList<>();

    public static final class Payment {
        String buyer;
        String seller;
        public long paid;
        public long refunded;
        public long released;
        public boolean voided;

        public long held() {
            return paid - refunded - released;
        }
    }

    public FakePayments() {
        super(null, "http://payments.invalid");
    }

    // ------------------------------------------------------------------ for tests

    public long balance(String user) {
        synchronized (LOCK) {
            return BALANCES.getOrDefault(user, 0L);
        }
    }

    public void give(String user, long cents) {
        synchronized (LOCK) {
            BALANCES.merge(user, cents, Long::sum);
        }
    }

    public Payment order(String orderId) {
        synchronized (LOCK) {
            return ORDERS.get(orderId);
        }
    }

    /** As if the order had been paid at checkout. */
    public void paid(String orderId, String buyer, String seller, long cents) {
        give(buyer, cents);
        hold(orderId, "ORD", buyer, seller, cents);
    }

    public List<StockReleaseRequested> stockReleases(String operationId) {
        synchronized (LOCK) {
            return STOCK_RELEASES.stream().filter(r -> r.operationId().equals(operationId)).toList();
        }
    }

    // ------------------------------------------------------------------ what core calls

    @Override
    public void hold(String orderId, String orderNumber, String buyerId, String sellerId, long cents) {
        synchronized (LOCK) {
            Payment p = ORDERS.computeIfAbsent(orderId, k -> new Payment());
            if (p.voided) {
                throw ApiException.conflict("This checkout was cancelled");
            }
            if (p.paid > 0) {
                return;
            }
            take(buyerId, cents);
            p.buyer = buyerId;
            p.seller = sellerId;
            p.paid = cents;
        }
    }

    @Override
    public void changeHold(String orderId, String operationId, long cents) {
        synchronized (LOCK) {
            Payment p = ORDERS.get(orderId);
            if (p == null) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Payments service unavailable");
            }
            if (p.voided || p.refunded + p.released > 0) {
                throw ApiException.conflict("Money has already left this order; its total can't change");
            }
            take(p.buyer, cents - p.paid);
            p.paid = cents;
        }
    }

    @Override
    public void voidHold(String orderId) {
        synchronized (LOCK) {
            Payment p = ORDERS.computeIfAbsent(orderId, k -> new Payment());
            refund(p, p.held());
            p.voided = true;
        }
    }

    @Override
    public void topUp(String operationKey, String userId, long cents) {
        synchronized (LOCK) {
            if (KEYS.add(operationKey)) {
                give(userId, cents);
            }
        }
    }

    // ------------------------------------------------------------------ import of the old wallets

    private final Map<String, OldTransaction> imported = new java.util.LinkedHashMap<>();
    private boolean importFinished;

    public List<OldTransaction> imported() {
        return List.copyOf(imported.values());
    }

    public boolean importFinished() {
        return importFinished;
    }

    @Override
    public boolean startImport() {
        return importFinished;
    }

    @Override
    public void importTransactions(List<OldTransaction> batch) {
        batch.forEach(t -> imported.putIfAbsent(t.id(), t));
    }

    @Override
    public CheckResult checkImport(List<ExpectedWallet> wallets, List<ExpectedOrder> orders) {
        List<Difference> adjusted = wallets.stream().map(w -> new Difference(w.userId(), w.balanceCents(),
                imported.values().stream().filter(t -> t.userId().equals(w.userId())).mapToLong(OldTransaction::amountCents).sum()))
                .filter(d -> d.expectedCents() != d.actualCents()).toList();
        List<Difference> mismatched = orders.stream().map(o -> new Difference(o.orderId(), o.heldCents(),
                -imported.values().stream().filter(t -> o.orderId().equals(t.orderId())).mapToLong(OldTransaction::amountCents).sum()))
                .filter(d -> d.expectedCents() != d.actualCents()).toList();
        return new CheckResult(adjusted, mismatched);
    }

    @Override
    public void finishImport() {
        importFinished = true;
    }

    // ------------------------------------------------------------------ what core sends

    @RabbitListener(queues = OrderInstructions.SETTLEMENT_QUEUE)
    public void settle(Message message) {
        SettlementRequested m = JSON.readValue(message.getBody(), SettlementRequested.class);
        synchronized (LOCK) {
            Payment p = ORDERS.get(m.orderId());
            if (p == null || !KEYS.add(m.operationKey())) {
                return;
            }
            switch (m.action()) {
                case RELEASE -> {
                    give(p.seller, p.held());
                    p.released += p.held();
                }
                case REFUND_ALL -> refund(p, p.paid - p.refunded);
                case REFUND_AMOUNT -> refund(p, Math.min(m.amountCents(), p.paid - p.refunded));
            }
        }
    }

    @RabbitListener(queues = OrderInstructions.STOCK_RELEASE_QUEUE)
    public void release(Message message) {
        synchronized (LOCK) {
            STOCK_RELEASES.add(JSON.readValue(message.getBody(), StockReleaseRequested.class));
        }
    }

    private void refund(Payment p, long cents) {
        if (cents > 0) {
            long reversal = Math.max(0, cents - p.held());
            if (reversal > 0) {
                give(p.seller, -reversal);
                p.released -= reversal;
            }
            give(p.buyer, cents);
            p.refunded += cents;
        }
    }

    private static void take(String user, long cents) {
        if (cents > 0 && BALANCES.getOrDefault(user, 0L) < cents) {
            throw ApiException.conflict("Insufficient wallet balance");
        }
        BALANCES.merge(user, -cents, Long::sum);
    }
}
