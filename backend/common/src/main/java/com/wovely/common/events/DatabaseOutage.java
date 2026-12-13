package com.wovely.common.events;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.TransactionException;

/**
 * For consumers whose messages must not be given up on (PLAN.md 8.4): while the database is away, keep the message and
 * try again, instead of using up the listener's few retries and dead-lettering it. The work has to be repeatable.
 */
public final class DatabaseOutage {

    private static final Logger log = LoggerFactory.getLogger(DatabaseOutage.class);

    private DatabaseOutage() {
    }

    public static void waitOut(Duration pause, Runnable work) {
        while (true) {
            try {
                work.run();
                return;
            } catch (DataAccessResourceFailureException | PessimisticLockingFailureException | TransactionException e) {
                log.warn("Database unavailable, trying again in {}: {}", pause, e.getMessage());
                try {
                    Thread.sleep(pause.toMillis());
                } catch (InterruptedException stopping) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }
}
