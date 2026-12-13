package com.wovely.payments.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.wovely.payments.models.AccountKind;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.models.WalletLine;

/**
 * SQL of the ledger (V1__ledger.sql). Callers run it inside a transaction and take locks in this order: operation,
 * order payment, accounts by id.
 */
@Repository
public class LedgerStore {

    public static final String PLATFORM = "platform";

    public record Operation(String request, String answer) {
    }

    /** {@code cents} into ({@code +}) or out of ({@code -}) an account. */
    public record Posting(long account, long cents) {
    }

    private final JdbcClient db;

    public LedgerStore(JdbcClient db) {
        this.db = db;
    }

    // ------------------------------------------------------------------ opening (V2__ledger_opening.sql)

    public boolean isOpen() {
        return db.sql("SELECT opened_at IS NOT NULL FROM ledger_state").query(Boolean.class).single();
    }

    /** {@link #isOpen}, and nobody can change it until the transaction ends: imports run one after another. */
    public boolean lockState() {
        return db.sql("SELECT opened_at IS NOT NULL FROM ledger_state FOR UPDATE").query(Boolean.class).single();
    }

    public void open() {
        db.sql("UPDATE ledger_state SET opened_at = now()").update();
    }

    public boolean hasOperationsExcept(String prefix, String otherPrefix) {
        return db.sql("""
                SELECT EXISTS (SELECT 1 FROM operations
                WHERE NOT starts_with(operation_key, ?) AND NOT starts_with(operation_key, ?))""")
                .params(prefix, otherPrefix).query(Boolean.class).single();
    }

    // ------------------------------------------------------------------ operations

    /** False if the key exists already; waits for a transaction that is using it right now. */
    public boolean begin(String operationKey, String request) {
        return db.sql("INSERT INTO operations (operation_key, request) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(operationKey, request).update() == 1;
    }

    public Operation operation(String operationKey) {
        return db.sql("SELECT request, answer FROM operations WHERE operation_key = ?").param(operationKey)
                .query(Operation.class).single();
    }

    public void answer(String operationKey, String answer) {
        db.sql("UPDATE operations SET answer = ? WHERE operation_key = ?").params(answer, operationKey).update();
    }

    // ------------------------------------------------------------------ accounts and entries

    public long account(AccountKind kind, String owner) {
        return find(kind, owner).orElseGet(() -> {
            db.sql("INSERT INTO accounts (kind, owner_id) VALUES (?, ?) ON CONFLICT DO NOTHING")
                    .params(kind.name(), owner).update();
            return find(kind, owner).orElseThrow();
        });
    }

    private Optional<Long> find(AccountKind kind, String owner) {
        return db.sql("SELECT id FROM accounts WHERE kind = ? AND owner_id = ?").params(kind.name(), owner)
                .query(Long.class).optional();
    }

    /** Locks the accounts until the transaction ends, always lowest id first, so two movements can't deadlock. */
    public void lock(Long... accounts) {
        db.sql("SELECT id FROM accounts WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE")
                .param("ids", Arrays.asList(accounts)).query(Long.class).list();
    }

    public long balance(long account) {
        return db.sql("SELECT balance_cents FROM accounts WHERE id = ?").param(account).query(Long.class).single();
    }

    public long balance(AccountKind kind, String owner) {
        return db.sql("SELECT balance_cents FROM accounts WHERE kind = ? AND owner_id = ?").params(kind.name(), owner)
                .query(Long.class).optional().orElse(0L);
    }

    /** Moves {@code cents} from one account to the other as one balanced entry. */
    public void move(String operationKey, EntryType type, String orderId, String description, long from, long to,
            long cents) {
        post(operationKey, type, orderId, description, false, Instant.now(),
                List.of(new Posting(from, -cents), new Posting(to, cents)));
    }

    /** One entry; the database refuses it at commit unless the postings add up to zero. */
    public void post(String operationKey, EntryType type, String orderId, String description, boolean imported, Instant at,
            List<Posting> postings) {
        long entry = db.sql("""
                INSERT INTO entries (operation_key, type, order_id, description, imported, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id""")
                .params(operationKey, type.name(), orderId, description, imported, Timestamp.from(at))
                .query(Long.class).single();
        for (Posting p : postings) {
            db.sql("INSERT INTO postings (entry_id, account_id, amount_cents) VALUES (?, ?, ?)")
                    .params(entry, p.account(), p.cents()).update();
        }
    }

    public List<WalletLine> lines(String userId, int limit) {
        return db.sql("""
                SELECT p.id, e.type, p.amount_cents, p.balance_after_cents, e.order_id, e.description, e.occurred_at
                FROM postings p JOIN accounts a ON a.id = p.account_id JOIN entries e ON e.id = p.entry_id
                WHERE a.kind = 'AVAILABLE' AND a.owner_id = ?
                ORDER BY p.id DESC LIMIT ?""")
                .params(userId, limit)
                .query((rs, n) -> new WalletLine(rs.getString("id"), userId, EntryType.valueOf(rs.getString("type")),
                        rs.getLong("amount_cents"), rs.getLong("balance_after_cents"), rs.getString("order_id"),
                        rs.getString("description"), rs.getTimestamp("occurred_at").toInstant()))
                .list();
    }

    // ------------------------------------------------------------------ order payments

    /** The order's row, locked; created empty if it is new. */
    public OrderPayment openOrder(String orderId, String orderNumber, String buyerId, String sellerId) {
        db.sql("""
                INSERT INTO order_payments (order_id, order_number, buyer_id, seller_id) VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING""").params(orderId, orderNumber, buyerId, sellerId).update();
        return lockOrder(orderId).orElseThrow();
    }

    public Optional<OrderPayment> lockOrder(String orderId) {
        return db.sql("SELECT * FROM order_payments WHERE order_id = ? FOR UPDATE").param(orderId)
                .query(LedgerStore::orderPayment).optional();
    }

    public OrderPayment save(OrderPayment p) {
        return db.sql("""
                UPDATE order_payments SET paid_cents = ?, refunded_cents = ?, released_cents = ?, status = ?
                WHERE order_id = ? RETURNING *""")
                .params(p.paidCents(), p.refundedCents(), p.releasedCents(), p.status(), p.orderId())
                .query(LedgerStore::orderPayment).single();
    }

    private static OrderPayment orderPayment(ResultSet rs, int n) throws SQLException {
        return new OrderPayment(rs.getString("order_id"), rs.getString("order_number"), rs.getString("buyer_id"),
                rs.getString("seller_id"), rs.getLong("paid_cents"), rs.getLong("refunded_cents"),
                rs.getLong("released_cents"), rs.getString("status"));
    }

    // ------------------------------------------------------------------ trial balance

    public TrialBalance trialBalance() {
        Map<AccountKind, Long> totals = new EnumMap<>(AccountKind.class);
        db.sql("SELECT kind, sum(balance_cents) AS total FROM accounts GROUP BY kind")
                .query((rs, n) -> totals.put(AccountKind.valueOf(rs.getString("kind")), rs.getLong("total"))).list();
        List<Long> accounts = db.sql("""
                SELECT a.id FROM accounts a LEFT JOIN postings p ON p.account_id = a.id
                GROUP BY a.id HAVING a.balance_cents <> coalesce(sum(p.amount_cents), 0) ORDER BY a.id LIMIT 100""")
                .query(Long.class).list();
        List<String> orders = db.sql("""
                SELECT coalesce(o.order_id, a.owner_id)
                FROM order_payments o FULL JOIN (SELECT * FROM accounts WHERE kind = 'ESCROW') a ON a.owner_id = o.order_id
                WHERE coalesce(o.paid_cents - o.refunded_cents - o.released_cents, 0) <> coalesce(a.balance_cents, 0)
                ORDER BY 1 LIMIT 100""").query(String.class).list();
        return new TrialBalance(totals, totals.values().stream().mapToLong(Long::longValue).sum(), accounts, orders);
    }
}
