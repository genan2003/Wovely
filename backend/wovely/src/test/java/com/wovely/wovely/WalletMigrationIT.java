package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.PaymentsClient.OldTransaction;
import com.wovely.wovely.config.WalletMigration;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;

/** PLAN.md 8.4 — core's half of the handover, from documents as the old wallet wrote them. Payments' half: LedgerImportIT. */
class WalletMigrationIT extends AbstractMongoIT {

    @Autowired MongoTemplate mongo;
    @Autowired LockProvider locks;

    private final String ana = new ObjectId().toHexString();
    private final String mihai = new ObjectId().toHexString();
    private final String order = new ObjectId().toHexString();
    private final Instant day = Instant.parse("2026-11-01T10:00:00Z");
    private final FakePayments payments = new FakePayments();

    @BeforeEach
    @AfterEach
    void onlyThisTestsWallets() {
        for (String c : List.of("wallets", "wallet_transactions")) {
            mongo.getCollection(c).deleteMany(new Document());
        }
        mongo.getCollection("orders").deleteMany(new Document("order_number", "ORD-MIG"));
        mongo.getCollection("orders").updateMany(new Document(), new Document("$unset", new Document("paidCents", "")));
        mongo.getCollection("migrations").deleteMany(new Document("_id", WalletMigration.MARKER));
    }

    private WalletMigration migration(FakePayments target, Duration patience) {
        return new WalletMigration(mongo, target, locks, true, patience);
    }

    private void transaction(int minute, String user, String type, long cents, String orderId) {
        mongo.getCollection("wallet_transactions").insertOne(new Document("userId", user).append("type", type)
                .append("amountCents", cents).append("balanceAfterCents", 0L).append("orderId", orderId)
                .append("description", type).append("createdAt", Date.from(day.plusSeconds(60L * minute))));
    }

    private void wallet(String user, long cents) {
        mongo.getCollection("wallets").insertOne(new Document("_id", new ObjectId(user)).append("balanceCents", cents));
    }

    private void history() {
        transaction(3, mihai, "PAYOUT", 1200, order); // stored out of order on purpose
        transaction(1, ana, "TOP_UP", 5000, null);
        transaction(2, ana, "PAYMENT", -2000, order);
        wallet(ana, 3000);
        wallet(mihai, 1250); // 50 more than its transactions explain
        mongo.getCollection("orders").insertOne(new Document("_id", new ObjectId(order)).append("order_number", "ORD-MIG")
                .append("buyer_id", ana).append("seller_id", mihai).append("paidCents", 2000L).append("payoutCents", 1200L)
                .append("version", 0L));
    }

    private Document marker() {
        return mongo.getCollection("migrations").find(new Document("_id", WalletMigration.MARKER)).first();
    }

    @Test
    void everythingIsHandedOverOldestFirstWithItsOrder() {
        history();
        migration(payments, Duration.ofSeconds(5)).runOnce();

        assertThat(payments.imported()).extracting(OldTransaction::type).containsExactly("TOP_UP", "PAYMENT", "PAYOUT");
        assertThat(payments.imported().get(1)).satisfies(t -> {
            assertThat(t.userId()).isEqualTo(ana);
            assertThat(t.amountCents()).isEqualTo(-2000);
            assertThat(t.orderId()).isEqualTo(order);
            assertThat(t.orderNumber()).isEqualTo("ORD-MIG");
            assertThat(t.buyerId()).isEqualTo(ana);
            assertThat(t.sellerId()).isEqualTo(mihai);
            assertThat(t.createdAt()).isEqualTo(day.plusSeconds(120));
        });
        assertThat(payments.importFinished()).isTrue();
        assertThat(marker().getInteger("transactions")).isEqualTo(3);
        assertThat(marker().getList("adjustedWallets", String.class)).singleElement().asString().startsWith(mihai);
        assertThat(marker().getList("mismatchedOrders", String.class)).as("800 held, and both sides say so").isEmpty();
        assertThat(mongo.getCollection("wallet_transactions").countDocuments()).as("kept as a backup").isEqualTo(3);
    }

    @Test
    void itRunsOnceAndAFreshInstallHasNothingToMove() {
        migration(payments, Duration.ofSeconds(5)).runOnce();
        assertThat(payments.importFinished()).isTrue();
        history();
        FakePayments untouched = new FakePayments();
        migration(untouched, Duration.ofSeconds(5)).runOnce();
        assertThat(untouched.imported()).isEmpty();
    }

    @Test
    void moreThanOneBatch() {
        List<Document> many = new ArrayList<>();
        for (int i = 0; i < 1203; i++) {
            many.add(new Document("userId", ana).append("type", "TOP_UP").append("amountCents", 1L)
                    .append("createdAt", Date.from(day.plusSeconds(i))));
        }
        mongo.getCollection("wallet_transactions").insertMany(many);
        migration(payments, Duration.ofSeconds(5)).runOnce();
        assertThat(payments.imported()).hasSize(1203);
    }

    @Test
    void anInterruptedRunStartsAgain() {
        history();
        FakePayments flaky = new FakePayments() {
            private int calls;

            @Override
            public CheckResult checkImport(List<ExpectedWallet> w, List<ExpectedOrder> o) {
                if (calls++ == 0) {
                    throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "payments restarted");
                }
                return super.checkImport(w, o);
            }
        };
        migration(flaky, Duration.ofSeconds(20)).runOnce();
        assertThat(flaky.imported()).hasSize(3);
        assertThat(flaky.importFinished()).isTrue();
        assertThat(marker()).isNotNull();
    }

    @Test
    void coreDoesNotStartWithoutTheOldBalances() {
        FakePayments refusing = new FakePayments() {
            @Override
            public boolean startImport() {
                throw ApiException.conflict("The ledger already holds movements that are not from the old wallet");
            }
        };
        assertThatThrownBy(() -> migration(refusing, Duration.ofSeconds(5)).start())
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("already holds movements");
        assertThat(marker()).isNull();
    }

    @Test
    void aSecondInstanceWaitsForTheFirst() {
        var first = locks.lock(new LockConfiguration(Instant.now(), "payments.wallet-migration", Duration.ofMinutes(1),
                Duration.ZERO)).orElseThrow();
        try {
            assertThatThrownBy(() -> migration(payments, Duration.ofMillis(500)).runOnce()).hasMessageContaining("within");
            assertThat(payments.importFinished()).isFalse();
        } finally {
            first.unlock();
        }
    }
}
