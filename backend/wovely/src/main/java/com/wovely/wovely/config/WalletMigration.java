package com.wovely.wovely.config;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.PaymentsClient;
import com.wovely.wovely.clients.PaymentsClient.CheckResult;
import com.wovely.wovely.clients.PaymentsClient.ExpectedOrder;
import com.wovely.wovely.clients.PaymentsClient.ExpectedWallet;
import com.wovely.wovely.clients.PaymentsClient.OldTransaction;
import com.wovely.wovely.models.Order;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;

/**
 * One-off: hands the old MongoDB wallets over to payments (PLAN.md 8.4, ADR 0010), before core accepts its first request
 * or starts a scheduled job. Payments keeps its ledger closed until this is done. Every step can be repeated, so an
 * interrupted run starts again. {@code wallets} and {@code wallet_transactions} are only read and stay as a backup.
 *
 * <p>Core doesn't start if it can't finish: without the old balances it would have to refuse every checkout anyway.
 */
@Component
public class WalletMigration implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WalletMigration.class);

    public static final String MARKER = "wallet-to-payments-v1";
    static final int BATCH = 500;

    private final MongoTemplate mongo;
    private final PaymentsClient payments;
    private final LockProvider locks;
    private final boolean onStartup;
    private final Duration patience;
    private volatile boolean running;

    public WalletMigration(MongoTemplate mongo, PaymentsClient payments, LockProvider locks,
            @Value("${payments.migration.on-startup:true}") boolean onStartup,
            @Value("${payments.migration.patience:PT10M}") Duration patience) {
        this.mongo = mongo;
        this.payments = payments;
        this.locks = locks;
        this.onStartup = onStartup;
        this.patience = patience;
    }

    @Override
    public void start() {
        if (onStartup) {
            runOnce();
        }
        running = true;
    }

    /** Before the web server (which starts late) and everything else with a lifecycle. */
    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Runs the migration unless it was done before; waits while another instance does it or payments isn't up yet. */
    public void runOnce() {
        Instant giveUp = Instant.now().plus(patience);
        while (!done()) {
            var lock = locks.lock(new LockConfiguration(Instant.now(), "payments.wallet-migration", Duration.ofMinutes(30),
                    Duration.ZERO));
            if (lock.isPresent()) {
                try {
                    if (!done()) {
                        migrate();
                    }
                    return;
                } catch (ApiException e) {
                    if (e.getStatus() != HttpStatus.SERVICE_UNAVAILABLE) {
                        throw new IllegalStateException("The old wallets can't be moved to payments: " + e.getMessage(), e);
                    }
                    log.warn("Payments isn't ready for the old wallets yet, trying again");
                } finally {
                    lock.get().unlock();
                }
            }
            if (Instant.now().isAfter(giveUp)) {
                throw new IllegalStateException("The old wallets were not moved to payments within " + patience);
            }
            pause();
        }
    }

    private boolean done() {
        return mongo.exists(new Query(where("_id").is(MARKER)), "migrations");
    }

    private void migrate() {
        int moved = 0;
        List<PaymentsClient.Difference> adjusted = new ArrayList<>();
        List<PaymentsClient.Difference> mismatched = new ArrayList<>();
        if (!payments.startImport()) {
            moved = inBatches(new Query().with(Sort.by("createdAt", "_id")).allowDiskUse(true), "wallet_transactions",
                    batch -> payments.importTransactions(transactions(batch)));
            Consumer<CheckResult> collect = r -> {
                adjusted.addAll(r.adjustedWallets());
                mismatched.addAll(r.mismatchedOrders());
            };
            inBatches(new Query(), "wallets", batch -> collect.accept(payments.checkImport(
                    batch.stream().map(w -> new ExpectedWallet(w.get("_id").toString(), cents(w, "balanceCents"))).toList(),
                    List.of())));
            inBatches(new Query(where("paidCents").ne(null)), "orders", batch -> collect.accept(payments.checkImport(
                    List.of(), batch.stream().map(o -> new ExpectedOrder(o.get("_id").toString(),
                            cents(o, "paidCents") - cents(o, "walletRefundedCents") - cents(o, "payoutCents"))).toList())));
            payments.finishImport();
        }
        mongo.save(new Document("_id", MARKER).append("finishedAt", new Date()).append("transactions", moved)
                .append("adjustedWallets", describe(adjusted)).append("mismatchedOrders", describe(mismatched)), "migrations");
        log.info("Moved {} wallet transaction(s) to payments", moved);
        adjusted.forEach(d -> log.warn("Wallet {} showed {} cents but its transactions add up to {}; it keeps what it showed",
                d.id(), d.expectedCents(), d.actualCents()));
        mismatched.forEach(d -> log.warn("Order {} says {} cents are held, its transactions say {}; please check it",
                d.id(), d.expectedCents(), d.actualCents()));
    }

    private List<OldTransaction> transactions(List<Document> batch) {
        List<String> orderIds = batch.stream().map(t -> t.getString("orderId")).filter(Objects::nonNull).distinct().toList();
        Query some = new Query(where("_id").in(orderIds));
        some.fields().include("order_number", "buyer_id", "seller_id");
        Map<String, Order> orders = mongo.find(some, Order.class).stream()
                .collect(Collectors.toMap(Order::getId, Function.identity()));
        return batch.stream().map(t -> {
            Order o = t.getString("orderId") == null ? null : orders.get(t.getString("orderId"));
            return new OldTransaction(t.get("_id").toString(), t.getString("userId"), t.getString("type"),
                    cents(t, "amountCents"), t.getString("orderId"), o == null ? null : o.getOrderNumber(),
                    o == null ? null : o.getBuyerId(), o == null ? null : o.getSellerId(), t.getString("description"),
                    t.getDate("createdAt") == null ? Instant.EPOCH : t.getDate("createdAt").toInstant());
        }).toList();
    }

    private int inBatches(Query query, String collection, Consumer<List<Document>> work) {
        int count = 0;
        List<Document> batch = new ArrayList<>(BATCH);
        try (Stream<Document> all = mongo.stream(query, Document.class, collection)) {
            for (var it = all.iterator(); it.hasNext();) {
                batch.add(it.next());
                count++;
                if (batch.size() == BATCH || !it.hasNext()) {
                    work.accept(batch);
                    batch = new ArrayList<>(BATCH);
                }
            }
        }
        return count;
    }

    private static List<String> describe(List<PaymentsClient.Difference> differences) {
        return differences.stream().map(d -> d.id() + ": " + d.expectedCents() + " shown, " + d.actualCents() + " found").toList();
    }

    private static long cents(Document d, String field) {
        return d.get(field) instanceof Number n ? n.longValue() : 0;
    }

    private static void pause() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while moving the old wallets to payments", e);
        }
    }
}
