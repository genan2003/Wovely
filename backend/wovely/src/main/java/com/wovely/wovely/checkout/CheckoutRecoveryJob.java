package com.wovely.wovely.checkout;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Finishes or undoes checkouts nobody is working on any more (PLAN.md 8.4). A live checkout gives a sign of life before
 * every call, and a call gives up after 7 s, so two minutes of silence mean that core died or a service was away.
 */
@Component
public class CheckoutRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(CheckoutRecoveryJob.class);

    private final CheckoutStore store;
    private final CheckoutSaga saga;
    private final Clock clock;
    private final Duration silence;

    public CheckoutRecoveryJob(CheckoutStore store, CheckoutSaga saga, Clock clock,
            @Value("${checkout.recovery.after:PT2M}") Duration silence) {
        this.store = store;
        this.saga = saga;
        this.clock = clock;
        this.silence = silence;
    }

    @Scheduled(fixedDelayString = "${checkout.recovery.interval:PT1M}", initialDelayString = "${checkout.recovery.interval:PT1M}")
    @SchedulerLock(name = "checkout.recovery")
    public void recover() {
        for (Checkout c : store.abandoned(clock.instant().minus(silence))) {
            try {
                saga.recover(c);
            } catch (RuntimeException e) {
                log.warn("Checkout {} is still {}; trying again later: {}", c.getId(), c.getState(), e.getMessage());
            }
        }
    }
}
