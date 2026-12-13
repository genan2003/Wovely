package com.wovely.payments.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.payments.models.TrialBalance;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Checks the books every few minutes (PLAN.md 8.4) and reports what is wrong as {@code wovely.ledger.imbalance}: the
 * number of accounts and orders that disagree with their entries, plus one if everything together isn't zero. NaN
 * while that is unknown. Not computed per export, because it reads every posting.
 */
@Component
public class LedgerCheckJob {

    public static final String NAME = "wovely.ledger.imbalance";

    private static final Logger log = LoggerFactory.getLogger(LedgerCheckJob.class);

    private final LedgerService ledger;
    private volatile double problems = Double.NaN;

    public LedgerCheckJob(LedgerService ledger, MeterRegistry meters) {
        this.ledger = ledger;
        Gauge.builder(NAME, () -> problems).description("Accounts and orders that disagree with the ledger's entries")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${payments.ledger-check.interval:PT5M}", initialDelayString = "${payments.ledger-check.initial-delay:PT15S}")
    public void check() {
        try {
            TrialBalance t = ledger.trialBalance();
            problems = t.mismatchedAccounts().size() + t.mismatchedOrders().size() + (t.sumCents() == 0 ? 0 : 1);
            if (!t.balanced()) {
                log.error("The ledger doesn't add up: {}", t);
            }
        } catch (RuntimeException e) {
            problems = Double.NaN;
            log.warn("The ledger could not be checked: {}", e.getMessage());
        }
    }
}
