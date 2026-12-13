package com.wovely.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;

import com.wovely.common.error.ApiException;
import com.wovely.payments.models.EntryType;
import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.models.WalletLine;
import com.wovely.payments.services.LedgerService;
import com.wovely.payments.services.LedgerService.Result;
import com.wovely.payments.support.AbstractPostgresIT;

/** PLAN.md 8.4 on real PostgreSQL: the order money flow, repeats, races and the trial balance. */
class LedgerServiceIT extends AbstractPostgresIT {

    @Autowired LedgerService ledger;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();
    private final String order = "o-" + UUID.randomUUID();

    private static String key() {
        return "test:" + UUID.randomUUID();
    }

    private void fund(String user, long cents) {
        ledger.topUp(user, cents, key());
    }

    private OrderPayment hold(String orderId, long cents) {
        return ledger.hold(orderId, "ORD-1", buyer, seller, cents).answer();
    }

    private static void fails(HttpStatus status, String message, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(status);
            assertThat(e.getMessage()).contains(message);
        });
    }

    /** The books must balance after every test, whatever it did. */
    @AfterEach
    void theBooksBalance() {
        TrialBalance t = ledger.trialBalance();
        assertThat(t.sumCents()).isZero();
        assertThat(t.mismatchedAccounts()).isEmpty();
        assertThat(t.mismatchedOrders()).isEmpty();
        assertThat(t.balanced()).isTrue();
    }

    @Test
    void topUpsAddUpAndAreListedNewestFirst() {
        assertThat(ledger.balanceCents(buyer)).isZero();
        assertThat(ledger.lines(buyer, 10)).isEmpty();
        assertThat(ledger.topUp(buyer, 1234, key()).answer()).isEqualTo(1234);
        assertThat(ledger.topUp(buyer, 66, key()).answer()).isEqualTo(1300);

        List<WalletLine> lines = ledger.lines(buyer, 10);
        assertThat(lines).extracting(WalletLine::amountCents).containsExactly(66L, 1234L);
        assertThat(lines.get(0)).satisfies(l -> {
            assertThat(l.type()).isEqualTo(EntryType.TOP_UP);
            assertThat(l.balanceAfterCents()).isEqualTo(1300);
            assertThat(l.userId()).isEqualTo(buyer);
            assertThat(l.createdAt()).isNotNull();
        });
        assertThat(ledger.lines(buyer, 1)).hasSize(1);
    }

    @Test
    void aHoldNeedsEnoughMoneyAndMovesItToEscrow() {
        fails(HttpStatus.CONFLICT, "Insufficient wallet balance", () -> hold(order, 2000));
        fund(buyer, 2500);
        assertThat(hold(order, 2000)).satisfies(p -> {
            assertThat(p.paidCents()).isEqualTo(2000);
            assertThat(p.heldCents()).isEqualTo(2000);
        });
        assertThat(ledger.balanceCents(buyer)).isEqualTo(500);
        assertThat(ledger.lines(buyer, 1)).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo(EntryType.PAYMENT);
            assertThat(l.amountCents()).isEqualTo(-2000);
            assertThat(l.orderId()).isEqualTo(order);
            assertThat(l.description()).isEqualTo("Order ORD-1");
        });
    }

    @Test
    void releasePaysTheSellerOnce() {
        fund(buyer, 3000);
        hold(order, 3000);
        assertThat(ledger.release(order).replayed()).isFalse();
        assertThat(ledger.release(order).replayed()).isTrue();
        assertThat(ledger.balanceCents(seller)).isEqualTo(3000);
        assertThat(ledger.lines(seller, 10)).extracting(WalletLine::type).containsExactly(EntryType.PAYOUT);
    }

    @Test
    void refundGivesBackWhatIsLeftOnce() {
        fund(buyer, 3000);
        hold(order, 3000);
        ledger.refund(order, "return:r1-" + order, 1000L);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(1000);
        ledger.refund(order, "refund:" + order, null);
        ledger.refund(order, "refund:" + order, null);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(3000);
        assertThat(ledger.release(order).answer().releasedCents()).as("nothing left to pay out").isZero();
        assertThat(ledger.balanceCents(seller)).isZero();
    }

    @Test
    void aRefundAfterThePayoutIsTakenBackFromTheSellerAndCapped() {
        fund(buyer, 4000);
        hold(order, 4000);
        ledger.release(order);
        ledger.refund(order, "return:a-" + order, 1500L);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(1500);
        assertThat(ledger.balanceCents(seller)).isEqualTo(2500);

        ledger.refund(order, "return:b-" + order, 99_900L); // capped at what was paid
        assertThat(ledger.balanceCents(buyer)).isEqualTo(4000);
        assertThat(ledger.balanceCents(seller)).isZero();
        assertThat(ledger.lines(seller, 10)).extracting(WalletLine::type)
                .containsExactly(EntryType.PAYOUT_REVERSAL, EntryType.PAYOUT_REVERSAL, EntryType.PAYOUT);
    }

    /** PLAN.md 9.2: a split dispute, in the buyer's own words list. */
    @Test
    void aSplitDisputeIsNamedInTheWallet() {
        fund(buyer, 2000);
        hold(order, 2000);
        ledger.refund(order, "dispute:" + order, 500L);
        ledger.release(order);
        assertThat(ledger.lines(buyer, 1).get(0).description()).isEqualTo("Dispute refund for order ORD-1");
        assertThat(ledger.balanceCents(seller)).isEqualTo(1500);
    }

    @Test
    void aSellerWhoSpentThePayoutOwesIt() {
        fund(buyer, 2000);
        hold(order, 2000);
        ledger.release(order);
        ledger.hold("o-" + UUID.randomUUID(), "ORD-2", seller, "other-" + seller, 1500);
        ledger.refund(order, "refund:" + order, null);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(2000);
        assertThat(ledger.balanceCents(seller)).isEqualTo(-1500);
        fails(HttpStatus.CONFLICT, "Insufficient", () -> ledger.hold("o-" + UUID.randomUUID(), "X", seller, buyer, 1));
    }

    /** Messages can overtake each other: the totals must not depend on it. */
    @Test
    void refundAndReleaseInEitherOrderEndTheSame() {
        String other = "o-" + UUID.randomUUID();
        fund(buyer, 6000);
        hold(order, 3000);
        hold(other, 3000);
        ledger.refund(order, "return:x-" + order, 1000L);
        OrderPayment a = ledger.release(order).answer();
        ledger.release(other);
        OrderPayment b = ledger.refund(other, "return:x-" + other, 1000L).answer();
        for (OrderPayment p : List.of(a, b)) {
            assertThat(p.refundedCents()).isEqualTo(1000);
            assertThat(p.releasedCents()).isEqualTo(2000);
            assertThat(p.heldCents()).isZero();
        }
        assertThat(ledger.balanceCents(buyer)).isEqualTo(2000);
        assertThat(ledger.balanceCents(seller)).isEqualTo(4000);
    }

    @Test
    void changingAHoldMovesOnlyTheDifference() {
        fund(buyer, 3000);
        hold(order, 2000);
        assertThat(ledger.changeHold(order, "edit:1-" + order, 2500).answer().paidCents()).isEqualTo(2500);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(500);
        fails(HttpStatus.CONFLICT, "Insufficient", () -> ledger.changeHold(order, "edit:2-" + order, 4000));
        assertThat(ledger.changeHold(order, "edit:3-" + order, 1000).answer().paidCents()).isEqualTo(1000);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(2000);
        assertThat(ledger.changeHold(order, "edit:4-" + order, 1000).answer().paidCents()).as("no change").isEqualTo(1000);

        ledger.release(order);
        fails(HttpStatus.CONFLICT, "already left", () -> ledger.changeHold(order, "edit:5-" + order, 500));
    }

    @Test
    void voidingReturnsTheMoneyAndBlocksTheOrder() {
        fund(buyer, 2000);
        hold(order, 2000);
        assertThat(ledger.voidHold(order).answer().status()).isEqualTo("VOIDED");
        ledger.voidHold(order);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(2000);
        fails(HttpStatus.CONFLICT, "cancelled", () -> ledger.changeHold(order, key(), 100));
    }

    /** A hold delayed by the network arrives after core gave up and voided it. */
    @Test
    void aHoldAfterItsVoidIsRefused() {
        fund(buyer, 2000);
        assertThat(ledger.voidHold(order).answer().paidCents()).isZero();
        fails(HttpStatus.CONFLICT, "cancelled", () -> hold(order, 2000));
        assertThat(ledger.balanceCents(buyer)).isEqualTo(2000);
    }

    @Test
    void aRepeatedKeyMovesMoneyOnceAndAnswersTheSame() {
        String key = key();
        Result<Long> first = ledger.topUp(buyer, 1000, key);
        fund(buyer, 500);
        Result<Long> again = ledger.topUp(buyer, 1000, key);
        assertThat(first.replayed()).isFalse();
        assertThat(again).isEqualTo(new Result<>(1000L, true));
        assertThat(ledger.balanceCents(buyer)).isEqualTo(1500);

        OrderPayment held = hold(order, 700);
        assertThat(ledger.hold(order, "ORD-1", buyer, seller, 700)).isEqualTo(new Result<>(held, true));
        assertThat(ledger.balanceCents(buyer)).isEqualTo(800);
    }

    @Test
    void aKeyReusedForSomethingElseIs422() {
        String key = key();
        ledger.topUp(buyer, 1000, key);
        fails(HttpStatus.UNPROCESSABLE_CONTENT, "already used", () -> ledger.topUp(buyer, 2000, key));
        fails(HttpStatus.UNPROCESSABLE_CONTENT, "already used", () -> ledger.topUp(seller, 1000, key));
        hold(order, 500);
        fails(HttpStatus.UNPROCESSABLE_CONTENT, "already used", () -> hold(order, 600));
        assertThat(ledger.balanceCents(buyer)).isEqualTo(500);
    }

    @Test
    void aFailedOperationFreesItsKey() {
        fails(HttpStatus.CONFLICT, "Insufficient", () -> hold(order, 1000));
        fund(buyer, 1000);
        assertThat(hold(order, 1000).paidCents()).isEqualTo(1000);
    }

    @Test
    void anOrderWithoutAHoldIsNotFound() {
        fails(HttpStatus.NOT_FOUND, "No payment", () -> ledger.release(order));
        fails(HttpStatus.NOT_FOUND, "No payment", () -> ledger.refund(order, key(), null));
        fails(HttpStatus.NOT_FOUND, "No payment", () -> ledger.changeHold(order, key(), 100));
    }

    @Test
    void amountsMustBePositive() {
        fails(HttpStatus.BAD_REQUEST, "positive", () -> ledger.topUp(buyer, 0, key()));
        fails(HttpStatus.BAD_REQUEST, "positive", () -> hold(order, -1));
        fund(buyer, 100);
        hold(order, 100);
        fails(HttpStatus.BAD_REQUEST, "positive", () -> ledger.refund(order, key(), -5L));
        fails(HttpStatus.BAD_REQUEST, "positive", () -> ledger.changeHold(order, key(), 0));
    }

    // ------------------------------------------------------------------ races

    /** Runs all calls at once; returns how many succeeded. Anything but an ApiException fails the test. */
    private static int atOnce(List<Callable<?>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (Callable<?> call : calls) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        call.call();
                        return true;
                    } catch (ApiException e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int ok = 0;
            for (Future<Boolean> r : results) {
                ok += r.get(60, TimeUnit.SECONDS) ? 1 : 0;
            }
            return ok;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void fiftyHoldsAtOnceNeverOverdraw() throws Exception {
        fund(buyer, 10_000); // enough for exactly 10
        List<Callable<?>> holds = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String id = "o-" + UUID.randomUUID();
            holds.add(() -> hold(id, 1000));
        }
        assertThat(atOnce(holds)).isEqualTo(10);
        assertThat(ledger.balanceCents(buyer)).isZero();
    }

    @Test
    void theSameHoldSentTwentyTimesAtOnceIsOneHold() throws Exception {
        fund(buyer, 5000);
        List<Callable<?>> same = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            same.add(() -> hold(order, 1000));
        }
        assertThat(atOnce(same)).as("every sender gets the answer").isEqualTo(20);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(4000);
    }

    @Test
    void holdAndVoidAtOnceNeverKeepTheMoney() throws Exception {
        fund(buyer, 10_000);
        List<Callable<?>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String id = "o-" + UUID.randomUUID();
            calls.add(() -> hold(id, 1000));
            calls.add(() -> ledger.voidHold(id));
        }
        atOnce(calls);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(10_000);
    }

    /** Two people buying from each other, with refunds that touch both wallets: lock order must prevent deadlocks. */
    @Test
    void oppositeMovementsBetweenTwoUsersDoNotDeadlock() throws Exception {
        fund(buyer, 20_000);
        fund(seller, 20_000);
        List<Callable<?>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String there = "o-" + UUID.randomUUID();
            String back = "o-" + UUID.randomUUID();
            ledger.hold(there, "A", buyer, seller, 1000);
            ledger.hold(back, "B", seller, buyer, 1000);
            ledger.release(there);
            ledger.release(back);
            calls.add(() -> ledger.refund(there, "refund:" + there, null));
            calls.add(() -> ledger.refund(back, "refund:" + back, null));
        }
        assertThat(atOnce(calls)).isEqualTo(20);
        assertThat(ledger.balanceCents(buyer)).isEqualTo(20_000);
        assertThat(ledger.balanceCents(seller)).isEqualTo(20_000);
    }
}
