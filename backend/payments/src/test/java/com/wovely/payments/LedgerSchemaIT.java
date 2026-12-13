package com.wovely.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.services.LedgerService;
import com.wovely.payments.support.AbstractPostgresIT;

import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PLAN.md 8.4 — the rules the database enforces by itself, whatever the application does. Its own database: these tests
 * write to the ledger behind the service's back, which the trial balance of other tests would rightly report.
 */
@SpringBootTest(properties = "spring.rabbitmq.listener.simple.auto-startup=false")
@ActiveProfiles("test")
class LedgerSchemaIT {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(AbstractPostgresIT.IMAGE);

    static {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Autowired JdbcClient db;
    @Autowired TransactionTemplate tx;
    @Autowired LedgerService ledger;

    private final String user = "u-" + UUID.randomUUID();
    private final String order = "o-" + UUID.randomUUID();

    private long account(String kind, String owner) {
        db.sql("INSERT INTO accounts (kind, owner_id) VALUES (?, ?) ON CONFLICT DO NOTHING").params(kind, owner).update();
        return db.sql("SELECT id FROM accounts WHERE kind = ? AND owner_id = ?").params(kind, owner)
                .query(Long.class).single();
    }

    private long clearing() {
        return account("TOPUP_CLEARING", "platform");
    }

    private long balance(long account) {
        return db.sql("SELECT balance_cents FROM accounts WHERE id = ?").param(account).query(Long.class).single();
    }

    private long entry(String type, boolean imported) {
        String key = "test:" + UUID.randomUUID();
        db.sql("INSERT INTO operations (operation_key, request) VALUES (?, 'h')").param(key).update();
        return db.sql("INSERT INTO entries (operation_key, type, imported) VALUES (?, ?, ?) RETURNING id")
                .params(key, type, imported).query(Long.class).single();
    }

    private void posting(long entry, long account, long cents) {
        db.sql("INSERT INTO postings (entry_id, account_id, amount_cents) VALUES (?, ?, ?)")
                .params(entry, account, cents).update();
    }

    private long move(String type, boolean imported, long from, long to, long cents) {
        return tx.execute(s -> {
            long e = entry(type, imported);
            posting(e, from, -cents);
            posting(e, to, cents);
            return e;
        });
    }

    private static void refused(String why, ThrowingCallable change) {
        assertThatThrownBy(change).rootCause().hasMessageContaining(why);
    }

    @Test
    void aPostingUpdatesTheBalanceItRecords() {
        long available = account("AVAILABLE", user);
        long e = move("TOP_UP", false, clearing(), available, 500);
        assertThat(balance(available)).isEqualTo(500);
        assertThat(db.sql("SELECT balance_after_cents FROM postings WHERE entry_id = ? AND account_id = ?")
                .params(e, available).query(Long.class).single()).isEqualTo(500);
    }

    @Test
    void anUnbalancedEntryIsRefusedAtCommit() {
        long available = account("AVAILABLE", user);
        refused("does not balance", () -> tx.executeWithoutResult(s -> {
            long e = entry("TOP_UP", false);
            posting(e, clearing(), -500);
            posting(e, available, 499);
        }));
        assertThat(balance(available)).isZero();
    }

    @Test
    void anEntryWithoutPostingsIsRefused() {
        refused("does not balance", () -> tx.executeWithoutResult(s -> entry("TOP_UP", false)));
    }

    @Test
    void addingAPostingToAnOldEntryIsRefused() {
        long available = account("AVAILABLE", user);
        long e = move("TOP_UP", false, clearing(), available, 500);
        refused("does not balance", () -> posting(e, account("AVAILABLE", user + "-2"), 100));
    }

    @Test
    void entriesAndPostingsCannotBeChangedOrDeleted() {
        long e = move("TOP_UP", false, clearing(), account("AVAILABLE", user), 500);
        refused("append-only", () -> db.sql("UPDATE postings SET amount_cents = 1 WHERE entry_id = ?").param(e).update());
        refused("append-only", () -> db.sql("DELETE FROM postings WHERE entry_id = ?").param(e).update());
        refused("append-only", () -> db.sql("UPDATE entries SET type = 'REFUND' WHERE id = ?").param(e).update());
        refused("append-only", () -> db.sql("DELETE FROM entries WHERE id = ?").param(e).update());
        refused("append-only", () -> db.sql("TRUNCATE postings, entries").update());
    }

    @Test
    void aBalanceCannotBeSetDirectly() {
        long available = account("AVAILABLE", user);
        refused("only postings", () -> db.sql("UPDATE accounts SET balance_cents = 999999 WHERE id = ?")
                .param(available).update());
        refused("only postings", () -> db.sql("INSERT INTO accounts (kind, owner_id, balance_cents) VALUES ('AVAILABLE', ?, 5)")
                .param(user + "-rich").update());
    }

    @Test
    void spendingMoreThanAvailableIsRefused() {
        long available = account("AVAILABLE", user);
        long escrow = account("ESCROW", order);
        move("TOP_UP", false, clearing(), available, 500);
        refused("insufficient funds", () -> move("PAYMENT", false, available, escrow, 501));
        move("PAYMENT", false, available, escrow, 500);
        assertThat(balance(available)).isZero();
    }

    @Test
    void onlyAPayoutReversalOrAnImportMayOverdraw() {
        long available = account("AVAILABLE", user);
        long escrow = account("ESCROW", order);
        move("PAYOUT_REVERSAL", false, available, escrow, 300);
        assertThat(balance(available)).isEqualTo(-300);
        move("PAYMENT", true, available, escrow, 100);
        assertThat(balance(available)).isEqualTo(-400);
        refused("insufficient funds", () -> move("PAYMENT", false, available, escrow, 1));
        move("TOP_UP", false, clearing(), available, 50); // paying part of a debt back is fine
        assertThat(balance(available)).isEqualTo(-350);
    }

    @Test
    void escrowNeverGoesNegative() {
        refused("insufficient funds", () -> move("REFUND", false, account("ESCROW", order), account("AVAILABLE", user), 1));
        refused("insufficient funds", () -> move("REFUND", true, account("ESCROW", order), account("AVAILABLE", user), 1));
    }

    @Test
    void anOrderCannotGiveBackMoreThanWasPaid() {
        db.sql("INSERT INTO order_payments (order_id, buyer_id, seller_id, paid_cents) VALUES (?, 'b', 's', 100)")
                .param(order).update();
        refused("order_payments_within_paid", () -> db.sql(
                "UPDATE order_payments SET refunded_cents = 60, released_cents = 41 WHERE order_id = ?").param(order).update());
    }

    @Test
    void theTrialBalanceReportsEscrowThatNoOrderAccountsFor() {
        long available = account("AVAILABLE", user);
        move("TOP_UP", false, clearing(), available, 500);
        move("PAYMENT", false, available, account("ESCROW", order), 500);
        TrialBalance t = ledger.trialBalance();
        assertThat(t.sumCents()).isZero();
        assertThat(t.mismatchedAccounts()).isEmpty();
        assertThat(t.mismatchedOrders()).contains(order);
        assertThat(t.balanced()).isFalse();
    }
}
