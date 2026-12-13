package com.wovely.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.wovely.common.error.ApiException;
import com.wovely.inventory.models.InventoryItem;
import com.wovely.inventory.stock.StockLedger;
import com.wovely.inventory.support.AbstractMongoIT;

/** PLAN.md 4.2 — inventory is the single, atomic writer of stock (real MongoDB). */
class StockLedgerIT extends AbstractMongoIT {

    @Autowired StockLedger ledger;
    @Autowired org.springframework.data.mongodb.core.MongoTemplate mongo;
    @Autowired com.wovely.inventory.stock.PriceCentsBackfill priceBackfill;

    private final String product = "p-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();

    private InventoryItem init(int qty) {
        return ledger.init(product, seller, qty, 2, new StockLedger.Details("Basket", 1000L, null, "Home", "Low", "Bike", true));
    }

    @Test
    void initIsIdempotentAndOnlySetsQuantityOnCreate() {
        InventoryItem first = init(5);
        assertThat(first.getStockQuantity()).isEqualTo(5);
        assertThat(first.getVersion()).isEqualTo(1);
        assertThat(first.getOutboxPending()).isTrue();
        InventoryItem again = init(999);
        assertThat(again.getStockQuantity()).as("existing level is kept").isEqualTo(5);
        assertThat(again.getVersion()).isEqualTo(2);
        assertThat(again.getId()).isEqualTo(first.getId());
    }

    @Test
    void everyChangeBumpsTheVersionAndMarksTheOutbox() {
        init(5);
        assertThat(ledger.reserve(product, seller, 2)).satisfies(i -> {
            assertThat(i.getStockQuantity()).isEqualTo(3);
            assertThat(i.getVersion()).isEqualTo(2);
        });
        assertThat(ledger.release(product, seller, 1).getStockQuantity()).isEqualTo(4);
        assertThat(ledger.restock(product, seller, 6).getStockQuantity()).isEqualTo(10);
        InventoryItem last = ledger.setLevel(product, seller, 7);
        assertThat(last.getStockQuantity()).isEqualTo(7);
        assertThat(last.getVersion()).isEqualTo(5);
        assertThat(last.getOutboxPending()).isTrue();
    }

    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private double reservations(String outcome) {
        var c = meters.find("wovely.stock.reservations").tag("outcome", outcome).counter();
        return c == null ? 0 : c.count();
    }

    @Test
    void reserveCountsReservedAndInsufficient() { // PLAN.md 10.1: stock-out rate on the business dashboard
        init(2);
        double reserved = reservations("reserved");
        double insufficient = reservations("insufficient");

        ledger.reserve(product, seller, 2);
        assertThatThrownBy(() -> ledger.reserve(product, seller, 1)).isInstanceOf(ApiException.class);

        assertThat(reservations("reserved") - reserved).isEqualTo(1.0);
        assertThat(reservations("insufficient") - insufficient).isEqualTo(1.0);
    }

    @Test
    void reserveOfUnknownItemCountsUnknown() {
        double unknown = reservations("unknown_item");
        assertThatThrownBy(() -> ledger.reserve("nope-" + UUID.randomUUID(), seller, 1)).isInstanceOf(ApiException.class);
        assertThat(reservations("unknown_item") - unknown).isEqualTo(1.0);
    }

    @Test
    void reserveGuards() {
        init(2);
        assertThatThrownBy(() -> ledger.reserve(product, seller, 3)).isInstanceOf(ApiException.class)
            .hasMessageContaining("Insufficient").extracting("status").hasToString("409 CONFLICT");
        assertThatThrownBy(() -> ledger.reserve(product, "other-seller", 1)).extracting("status").hasToString("404 NOT_FOUND");
        assertThatThrownBy(() -> ledger.reserve("nope", seller, 1)).extracting("status").hasToString("404 NOT_FOUND");
        assertThatThrownBy(() -> ledger.reserve(product, seller, 0)).extracting("status").hasToString("400 BAD_REQUEST");

        ledger.deactivate(product, seller);
        assertThatThrownBy(() -> ledger.reserve(product, seller, 1)).extracting("status").hasToString("404 NOT_FOUND");
        assertThat(ledger.release(product, seller, 1).getStockQuantity()).as("returns still restock archived items").isEqualTo(3);
    }

    @Test
    void concurrentReservationsNeverOversell() throws Exception {
        init(5);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        for (int i = 0; i < 40; i++) {
            pool.submit(() -> {
                try {
                    go.await();
                    ledger.reserve(product, seller, 1);
                    ok.incrementAndGet();
                } catch (Exception ignored) {
                }
            });
        }
        go.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        assertThat(ok.get()).isEqualTo(5);
        assertThat(ledger.find(product, seller).orElseThrow().getStockQuantity()).isZero();
    }

    // ---------------------------------------------------------------- PLAN.md 7.5 money as cents

    private org.bson.Document raw(String productId) {
        return mongo.getCollection("inventory_items").find(new org.bson.Document("productId", productId)).first();
    }

    @Test
    void registrationStoresThePriceInCents() {
        init(1);
        assertThat(raw(product)).containsEntry("priceCents", 1000L).doesNotContainKey("price");
    }

    @Test
    void legacyDoublePricesAreConvertedOnce() {
        String legacy = "p-legacy-" + UUID.randomUUID();
        mongo.getCollection("inventory_items").insertOne(new org.bson.Document("productId", legacy)
                .append("sellerId", seller).append("price", 42.5).append("stockQuantity", 3));
        assertThat(priceBackfill.backfill()).isGreaterThanOrEqualTo(1);
        assertThat(raw(legacy)).containsEntry("priceCents", 4250L).doesNotContainKey("price");
        assertThat(priceBackfill.backfill()).isZero();
    }

    // ---------------------------------------------------------------- PLAN.md 8.4 repeats and undo

    private int stock() {
        return ledger.find(product, seller).orElseThrow().getStockQuantity();
    }

    @Test
    void aRepeatedReservationTakesStockOnce() {
        init(5);
        InventoryItem first = ledger.reserve(product, seller, 2, "checkout:o-1:0");
        InventoryItem again = ledger.reserve(product, seller, 2, "checkout:o-1:0");
        assertThat(again.getStockQuantity()).isEqualTo(3);
        assertThat(again.getVersion()).as("nothing to publish").isEqualTo(first.getVersion());
        assertThat(ledger.reserve(product, seller, 2, "checkout:o-2:0").getStockQuantity()).as("another order").isEqualTo(1);
    }

    /** The answer to the first request got lost and meanwhile the last unit is gone: still the same answer. */
    @Test
    void aRepeatIsAnsweredEvenWhenNothingIsLeft() {
        init(2);
        ledger.reserve(product, seller, 2, "checkout:o-1:0");
        assertThat(ledger.reserve(product, seller, 2, "checkout:o-1:0").getStockQuantity()).isZero();
        ledger.deactivate(product, seller);
        assertThat(ledger.reserve(product, seller, 2, "checkout:o-1:0").getStockQuantity()).isZero();
    }

    @Test
    void aRefusedReservationCanBeTriedAgain() {
        init(1);
        assertThatThrownBy(() -> ledger.reserve(product, seller, 2, "checkout:o-1:0")).hasMessageContaining("Insufficient");
        ledger.restock(product, seller, 5);
        assertThat(ledger.reserve(product, seller, 2, "checkout:o-1:0").getStockQuantity()).isEqualTo(4);
    }

    @Test
    void anOperationIdReusedForSomethingElseIsRefused() {
        init(9);
        ledger.reserve(product, seller, 2, "op-1");
        assertThatThrownBy(() -> ledger.reserve(product, seller, 3, "op-1")).extracting("status").hasToString("409 CONFLICT");
        assertThatThrownBy(() -> ledger.release(product, seller, 2, "op-1")).extracting("status").hasToString("409 CONFLICT");
        ledger.release(product, seller, 1, "op-2");
        assertThatThrownBy(() -> ledger.reserve(product, seller, 1, "op-2")).extracting("status").hasToString("409 CONFLICT");
        assertThatThrownBy(() -> ledger.undo(product, seller, "op-2")).extracting("status").hasToString("409 CONFLICT");
        assertThat(stock()).isEqualTo(8);
    }

    @Test
    void aRepeatedReleaseGivesStockBackOnce() {
        init(5);
        ledger.release(product, seller, 2, "cancel:o-1:0");
        assertThat(ledger.release(product, seller, 2, "cancel:o-1:0").getStockQuantity()).isEqualTo(7);
        assertThatThrownBy(() -> ledger.release("nope", seller, 2, "cancel:o-1:0")).extracting("status").hasToString("404 NOT_FOUND");
    }

    @Test
    void undoReturnsExactlyWhatWasReservedOnce() {
        init(5);
        ledger.reserve(product, seller, 3, "checkout:o-1:0");
        InventoryItem undone = ledger.undo(product, seller, "checkout:o-1:0");
        assertThat(undone.getStockQuantity()).isEqualTo(5);
        assertThat(undone.getVersion()).as("published like any change").isEqualTo(3);
        assertThat(undone.getOutboxPending()).isTrue();
        assertThat(ledger.undo(product, seller, "checkout:o-1:0").getStockQuantity()).isEqualTo(5);
    }

    /** Core gave up on a slow reservation and undid it; then the reservation arrives. */
    @Test
    void aReservationThatArrivesAfterItsUndoIsRefused() {
        init(5);
        InventoryItem before = ledger.find(product, seller).orElseThrow();
        assertThat(ledger.undo(product, seller, "checkout:o-1:0").getVersion()).as("stock didn't change").isEqualTo(before.getVersion());
        assertThatThrownBy(() -> ledger.reserve(product, seller, 2, "checkout:o-1:0"))
            .hasMessageContaining("undone").extracting("status").hasToString("409 CONFLICT");
        assertThat(stock()).isEqualTo(5);
    }

    @Test
    void undoWorksOnArchivedItemsAndUnknownOnesAre404() {
        init(5);
        ledger.reserve(product, seller, 3, "checkout:o-1:0");
        ledger.deactivate(product, seller);
        assertThat(ledger.undo(product, seller, "checkout:o-1:0").getStockQuantity()).isEqualTo(5);
        assertThatThrownBy(() -> ledger.undo("nope", seller, "op")).extracting("status").hasToString("404 NOT_FOUND");
        assertThatThrownBy(() -> ledger.undo(product, "other-seller", "op")).extracting("status").hasToString("404 NOT_FOUND");
    }

    private void atOnce(int n, Runnable call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<?>> all = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            all.add(pool.submit(() -> {
                go.await();
                call.run();
                return null;
            }));
        }
        go.countDown();
        for (var f : all) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
    }

    @Test
    void thirtyIdenticalRequestsAtOnceCountOnce() throws Exception {
        init(10);
        atOnce(30, () -> ledger.reserve(product, seller, 4, "checkout:o-1:0")); // every sender gets an answer
        assertThat(stock()).isEqualTo(6);
        atOnce(30, () -> ledger.undo(product, seller, "checkout:o-1:0"));
        assertThat(stock()).isEqualTo(10);
        atOnce(30, () -> ledger.release(product, seller, 1, "cancel:o-9:0"));
        assertThat(stock()).isEqualTo(11);
    }

    @Test
    void reserveAndUndoAtOnceNeverKeepTheStock() throws Exception {
        init(50);
        for (int i = 0; i < 20; i++) {
            String op = "race:" + i;
            AtomicInteger turn = new AtomicInteger();
            atOnce(2, () -> {
                if (turn.getAndIncrement() == 0) {
                    try {
                        ledger.reserve(product, seller, 2, op);
                    } catch (ApiException undoneFirst) {
                        assertThat(undoneFirst).hasMessageContaining("undone");
                    }
                } else {
                    ledger.undo(product, seller, op);
                }
            });
        }
        assertThat(stock()).isEqualTo(50);
    }

    @Test
    void onlyTheLast500OperationsAreRemembered() {
        init(2000);
        for (int i = 0; i < 510; i++) {
            ledger.reserve(product, seller, 1, "op:" + i);
        }
        var ops = raw(product).getList("recentOps", org.bson.Document.class);
        assertThat(ops).hasSize(500);
        assertThat(ops.get(499).getString("op")).isEqualTo("op:509");
        ledger.reserve(product, seller, 1); // without an id, as before: nothing to remember
        assertThat(raw(product).getList("recentOps", org.bson.Document.class)).hasSize(500);
    }
}
