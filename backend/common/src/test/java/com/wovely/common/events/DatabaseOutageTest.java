package com.wovely.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

/** PLAN.md 8.4 — money and stock instructions wait for the database instead of ending in a dead-letter queue. */
class DatabaseOutageTest {

    private static final Duration PAUSE = Duration.ofMillis(5);

    @Test
    void waitsUntilTheDatabaseIsBack() {
        RuntimeException[] outage = { new DataAccessResourceFailureException("down"), new CannotCreateTransactionException("down"),
                new TransactionSystemException("gone mid-way"), new CannotAcquireLockException("busy") };
        AtomicInteger calls = new AtomicInteger();
        DatabaseOutage.waitOut(PAUSE, () -> {
            int n = calls.getAndIncrement();
            if (n < outage.length) {
                throw outage[n];
            }
        });
        assertThat(calls).hasValue(5);
    }

    @Test
    void otherFailuresAreNotRepeated() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> DatabaseOutage.waitOut(PAUSE, () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("a bug");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(1);
    }

    /** Shutting down: the message isn't acknowledged, so the broker delivers it again. */
    @Test
    void anInterruptStopsTheWaiting() {
        Thread.currentThread().interrupt();
        assertThatThrownBy(() -> DatabaseOutage.waitOut(Duration.ofMinutes(1), () -> {
            throw new DataAccessResourceFailureException("down");
        })).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(Thread.interrupted()).as("the flag stays set for the container").isTrue();
    }
}
