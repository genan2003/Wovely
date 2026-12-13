package com.wovely.payments.services;

import java.util.List;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.AccountKind;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.models.WalletLine;
import com.wovely.payments.repository.LedgerStore;

import tools.jackson.databind.json.JsonMapper;

/**
 * Every way money can move (PLAN.md 8.4, ADR 0010). Each call is one transaction under an operation key: repeating the
 * key returns the first answer and moves nothing, and a call that fails leaves nothing behind, so its key can be used
 * again.
 *
 * <p>Order flow: {@link #hold} at checkout, then {@link #release} to the seller or {@link #refund} to the buyer.
 * What is left is worked out here under the order's lock, so refund and release end the same in either order.
 */
@Service
@Transactional
public class LedgerService {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** @param replayed the key was used before: {@code answer} is the one given then */
    public record Result<T>(T answer, boolean replayed) {
    }

    /** End of the description of a hold that changed with the order; {@link ImportService} recognises old ones by it. */
    static final String CHANGED_BY_SELLER = " changed by seller";

    private final LedgerStore store;
    private volatile boolean open;

    public LedgerService(LedgerStore store) {
        this.store = store;
    }

    // ------------------------------------------------------------------ read

    @Transactional(readOnly = true)
    public long balanceCents(String userId) {
        requireOpen();
        return store.balance(AccountKind.AVAILABLE, userId);
    }

    @Transactional(readOnly = true)
    public List<WalletLine> lines(String userId, int limit) {
        requireOpen();
        return store.lines(userId, Math.max(1, Math.min(limit, 100)));
    }

    /** One snapshot for all its queries, so movements in progress can't look like mistakes. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TrialBalance trialBalance() {
        return store.trialBalance();
    }

    // ------------------------------------------------------------------ movements

    /** Adds demo money; answers the new balance. */
    public Result<Long> topUp(String userId, long cents, String operationKey) {
        positive(cents);
        return once(operationKey, "top-up " + userId + " " + cents, Long.class, () -> {
            long user = store.account(AccountKind.AVAILABLE, userId);
            long clearing = store.account(AccountKind.TOPUP_CLEARING, LedgerStore.PLATFORM);
            store.lock(user, clearing);
            store.move(operationKey, EntryType.TOP_UP, null, "Top-up (demo, no real payment)", clearing, user, cents);
            return store.balance(user);
        });
    }

    /** Checkout: takes the order's total from the buyer into escrow. 409 without enough money or after a void. */
    public Result<OrderPayment> hold(String orderId, String orderNumber, String buyerId, String sellerId, long cents) {
        positive(cents);
        String key = "hold:" + orderId;
        return once(key, "hold " + buyerId + " " + sellerId + " " + cents, OrderPayment.class, () -> {
            OrderPayment p = store.openOrder(orderId, orderNumber, buyerId, sellerId);
            requireNotVoided(p);
            payIn(key, p, cents, "Order " + orderNumber);
            return store.save(with(p, cents, 0, 0, p.status()));
        });
    }

    /** The order's total changed before it shipped: charges or returns the difference. */
    public Result<OrderPayment> changeHold(String orderId, String operationKey, long targetCents) {
        positive(targetCents);
        return once(operationKey, "change-hold " + orderId + " " + targetCents, OrderPayment.class, () -> {
            OrderPayment p = require(orderId);
            requireNotVoided(p);
            if (p.refundedCents() + p.releasedCents() > 0) {
                throw ApiException.conflict("Money has already left this order; its total can't change");
            }
            long more = targetCents - p.paidCents();
            String why = "Order " + p.orderNumber() + CHANGED_BY_SELLER;
            if (more > 0) {
                payIn(operationKey, p, more, why);
            } else if (more < 0) {
                payBack(operationKey, p, -more, why);
            }
            return store.save(with(p, targetCents, 0, 0, p.status()));
        });
    }

    /** Undoes a checkout: returns what is held and refuses a hold that arrives later. */
    public Result<OrderPayment> voidHold(String orderId) {
        String key = "void:" + orderId;
        return once(key, "void", OrderPayment.class, () -> {
            OrderPayment p = store.openOrder(orderId, null, null, null);
            long held = p.heldCents();
            if (held > 0) {
                payBack(key, p, held, "Order " + p.orderNumber() + " was not placed");
            }
            return store.save(with(p, p.paidCents(), p.refundedCents() + held, p.releasedCents(), OrderPayment.VOIDED));
        });
    }

    /** Order completed: pays the seller what is still held. */
    public Result<OrderPayment> release(String orderId) {
        String key = "release:" + orderId;
        return once(key, "release", OrderPayment.class, () -> {
            OrderPayment p = require(orderId);
            long held = p.heldCents();
            if (held > 0) {
                long seller = store.account(AccountKind.AVAILABLE, p.sellerId());
                long escrow = store.account(AccountKind.ESCROW, orderId);
                store.lock(seller, escrow);
                store.move(key, EntryType.PAYOUT, orderId, "Payout for order " + p.orderNumber(), escrow, seller, held);
            }
            return store.save(with(p, p.paidCents(), p.refundedCents(), p.releasedCents() + held, p.status()));
        });
    }

    /**
     * Gives money back to the buyer: {@code cents}, capped at what they haven't got back yet, or everything left when
     * {@code null}. What escrow no longer holds is taken back from the seller, whose balance may go below zero.
     */
    public Result<OrderPayment> refund(String orderId, String operationKey, Long cents) {
        if (cents != null) {
            positive(cents);
        }
        return once(operationKey, "refund " + orderId + " " + (cents == null ? "all" : cents), OrderPayment.class, () -> {
            OrderPayment p = require(orderId);
            long refundable = p.paidCents() - p.refundedCents();
            long amount = cents == null ? refundable : Math.min(cents, refundable);
            if (amount == 0) {
                return p;
            }
            String why = (cents == null ? "Refund for order "
                    : operationKey.startsWith("dispute:") ? "Dispute refund for order " : "Return refund for order ") + p.orderNumber();
            long reversal = Math.max(0, amount - p.heldCents());
            if (reversal > 0) {
                long buyer = store.account(AccountKind.AVAILABLE, p.buyerId());
                long seller = store.account(AccountKind.AVAILABLE, p.sellerId());
                long escrow = store.account(AccountKind.ESCROW, orderId);
                store.lock(buyer, seller, escrow); // all three now: payBack below must not take a lock out of order
                store.move(operationKey, EntryType.PAYOUT_REVERSAL, orderId, why, seller, escrow, reversal);
            }
            payBack(operationKey, p, amount, why);
            return store.save(with(p, p.paidCents(), p.refundedCents() + amount, p.releasedCents() - reversal, p.status()));
        });
    }

    // ------------------------------------------------------------------ helpers

    private void payIn(String key, OrderPayment p, long cents, String why) {
        long buyer = store.account(AccountKind.AVAILABLE, p.buyerId());
        long escrow = store.account(AccountKind.ESCROW, p.orderId());
        store.lock(buyer, escrow);
        if (store.balance(buyer) < cents) {
            throw ApiException.conflict("Insufficient wallet balance");
        }
        store.move(key, EntryType.PAYMENT, p.orderId(), why, buyer, escrow, cents);
    }

    private void payBack(String key, OrderPayment p, long cents, String why) {
        long buyer = store.account(AccountKind.AVAILABLE, p.buyerId());
        long escrow = store.account(AccountKind.ESCROW, p.orderId());
        store.lock(buyer, escrow);
        store.move(key, EntryType.REFUND, p.orderId(), why, escrow, buyer, cents);
    }

    private <T> Result<T> once(String key, String request, Class<T> type, Supplier<T> work) {
        requireOpen();
        if (!store.begin(key, request)) {
            LedgerStore.Operation earlier = store.operation(key);
            if (!earlier.request().equals(request)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "This key was already used for a different request");
            }
            return new Result<>(JSON.readValue(earlier.answer(), type), true);
        }
        T answer = work.get();
        store.answer(key, JSON.writeValueAsString(answer));
        return new Result<>(answer, false);
    }

    private void requireOpen() {
        if (!open) { // it never closes again, so one look is enough
            if (!store.isOpen()) {
                throw new LedgerClosedException();
            }
            open = true;
        }
    }

    private OrderPayment require(String orderId) {
        return store.lockOrder(orderId).orElseThrow(() -> ApiException.notFound("No payment for order " + orderId));
    }

    private static void requireNotVoided(OrderPayment p) {
        if (p.voided()) {
            throw ApiException.conflict("This checkout was cancelled");
        }
    }

    private static OrderPayment with(OrderPayment p, long paid, long refunded, long released, String status) {
        return new OrderPayment(p.orderId(), p.orderNumber(), p.buyerId(), p.sellerId(), paid, refunded, released, status);
    }

    private static void positive(long cents) {
        if (cents <= 0) {
            throw ApiException.badRequest("The amount must be positive");
        }
    }
}
