package com.wovely.payments.services;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.AccountKind;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.repository.LedgerStore;
import com.wovely.payments.repository.LedgerStore.Posting;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Takes over the old MongoDB wallet, once (PLAN.md 8.4, ADR 0010). Core sends the old transactions oldest first, then the
 * balances they should add up to, then finishes, which opens the ledger. Every step can be repeated, so an interrupted
 * import simply starts again.
 */
@Service
@Transactional
public class ImportService {

    private static final Logger log = LoggerFactory.getLogger(ImportService.class);

    private static final String IMPORTED = "mongo:";
    private static final String ADJUSTED = "adjust:";

    /** A line of {@code wallet_transactions}; {@code amountCents} is signed as the user saw it. Order fields may be null. */
    public record OldTransaction(@NotBlank String id, @NotBlank String userId, @NotBlank String type, long amountCents,
            String orderId, String orderNumber, String buyerId, String sellerId, String description,
            @NotNull Instant createdAt) {
    }

    public record ExpectedWallet(@NotBlank String userId, long balanceCents) {
    }

    /** What an order's own counters say is still held for it. */
    public record ExpectedOrder(@NotBlank String orderId, long heldCents) {
    }

    public record Difference(String id, long expectedCents, long actualCents) {
    }

    public record CheckResult(List<Difference> adjustedWallets, List<Difference> mismatchedOrders) {
    }

    private final LedgerStore store;

    public ImportService(LedgerStore store) {
        this.store = store;
    }

    /**
     * @return true if the import was finished before: nothing to do. 409 if money was moved here without an import,
     *         because balances would then be counted twice.
     */
    public boolean start() {
        if (store.lockState()) {
            return true;
        }
        if (store.hasOperationsExcept(IMPORTED, ADJUSTED)) {
            throw ApiException.conflict("The ledger already holds movements that are not from the old wallet");
        }
        return false;
    }

    /** Replays old transactions, one ledger entry each, with their original times. */
    public void transactions(List<OldTransaction> batch) {
        requireNotFinished();
        for (OldTransaction t : batch) {
            String key = IMPORTED + t.id();
            if (t.amountCents() != 0 && store.begin(key, "import")) {
                replay(key, t);
            }
        }
    }

    private void replay(String key, OldTransaction t) {
        long user = store.account(AccountKind.AVAILABLE, t.userId());
        EntryType type = EntryType.valueOf(t.type());
        long cents = Math.abs(t.amountCents());
        List<Posting> postings = new ArrayList<>();
        postings.add(new Posting(user, t.amountCents()));
        if (type == EntryType.TOP_UP) {
            postings.add(new Posting(store.account(AccountKind.TOPUP_CLEARING, LedgerStore.PLATFORM), -t.amountCents()));
        } else {
            long viaEscrow = t.orderId() == null ? 0 : settleOrder(t, type, cents);
            // The rest has no counterpart in the old data (a line got lost): booked where it can be seen
            long unexplained = cents - viaEscrow;
            int back = t.amountCents() < 0 ? 1 : -1;
            if (viaEscrow > 0) {
                postings.add(new Posting(store.account(AccountKind.ESCROW, t.orderId()), back * viaEscrow));
            }
            if (unexplained > 0) {
                log.warn("Old transaction {} ({}) moves {} cents that order {} doesn't hold", t.id(), type, unexplained,
                        t.orderId());
                postings.add(new Posting(adjustments(), back * unexplained));
            }
        }
        store.post(key, type, t.orderId(), t.description(), true, t.createdAt(), postings);
    }

    /** Updates the order's payment; returns how much of {@code cents} its escrow takes or gives. */
    private long settleOrder(OldTransaction t, EntryType type, long cents) {
        OrderPayment p = store.openOrder(t.orderId(), t.orderNumber(), t.buyerId() == null ? t.userId() : t.buyerId(),
                t.sellerId());
        long paid = p.paidCents();
        long refunded = p.refundedCents();
        long released = p.releasedCents();
        long moved;
        switch (type) {
            case PAYMENT -> {
                moved = cents;
                paid += moved;
            }
            case REFUND -> {
                moved = Math.min(cents, p.heldCents());
                if (t.description() != null && t.description().endsWith(LedgerService.CHANGED_BY_SELLER)) {
                    paid -= moved; // the order became cheaper; a refund proper would lock its total
                } else {
                    refunded += moved;
                }
            }
            case PAYOUT -> {
                moved = Math.min(cents, p.heldCents());
                released += moved;
            }
            case PAYOUT_REVERSAL -> {
                moved = Math.min(cents, released);
                released -= moved;
            }
            default -> moved = 0;
        }
        store.save(new OrderPayment(p.orderId(), p.orderNumber(), p.buyerId(), p.sellerId(), paid, refunded, released,
                p.status()));
        return moved;
    }

    /**
     * Compares the replay with what the old system showed. People keep the balance they saw: a difference is booked against
     * the adjustment account. Orders are only reported, since nobody can tell which side is right.
     */
    public CheckResult check(List<ExpectedWallet> wallets, List<ExpectedOrder> orders) {
        requireNotFinished();
        List<Difference> adjusted = new ArrayList<>();
        for (ExpectedWallet w : wallets) {
            long actual = store.balance(AccountKind.AVAILABLE, w.userId());
            long missing = w.balanceCents() - actual;
            if (missing != 0) {
                String key = ADJUSTED + w.userId() + ":" + UUID.randomUUID();
                store.begin(key, "adjust");
                store.post(key, EntryType.ADJUSTMENT, null, "Balance carried over", true, Instant.now(),
                        List.of(new Posting(store.account(AccountKind.AVAILABLE, w.userId()), missing),
                                new Posting(adjustments(), -missing)));
                adjusted.add(new Difference(w.userId(), w.balanceCents(), actual));
            }
        }
        List<Difference> mismatched = new ArrayList<>();
        for (ExpectedOrder o : orders) {
            long actual = store.balance(AccountKind.ESCROW, o.orderId());
            if (actual != o.heldCents()) {
                mismatched.add(new Difference(o.orderId(), o.heldCents(), actual));
            }
        }
        return new CheckResult(adjusted, mismatched);
    }

    /** Opens the ledger for good; 409 if the books don't balance. */
    public void finish() {
        if (store.lockState()) {
            return;
        }
        if (!store.trialBalance().balanced()) {
            throw ApiException.conflict("The books don't balance: " + store.trialBalance());
        }
        store.open();
        log.info("Import finished, the ledger is open");
    }

    private void requireNotFinished() {
        if (store.lockState()) {
            throw ApiException.conflict("The import is already finished");
        }
    }

    private long adjustments() {
        return store.account(AccountKind.MIGRATION_ADJUSTMENT, LedgerStore.PLATFORM);
    }
}
