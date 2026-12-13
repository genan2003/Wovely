package com.wovely.payments.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import com.wovely.payments.models.TrialBalance;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** PLAN.md 8.4 — the number the LedgerUnbalanced alert watches. */
class LedgerCheckJobTest {

    private final LedgerService ledger = mock(LedgerService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final LedgerCheckJob job = new LedgerCheckJob(ledger, meters);

    private double imbalance() {
        return meters.get("wovely.ledger.imbalance").gauge().value();
    }

    private static TrialBalance books(long sum, List<Long> accounts, List<String> orders) {
        return new TrialBalance(Map.of(), sum, accounts, orders);
    }

    @Test
    void unknownUntilTheFirstCheckThenZeroForGoodBooks() {
        assertThat(imbalance()).isNaN();
        when(ledger.trialBalance()).thenReturn(books(0, List.of(), List.of()));
        job.check();
        assertThat(imbalance()).isZero();
    }

    @Test
    void countsEverythingThatIsWrong() {
        when(ledger.trialBalance()).thenReturn(books(5, List.of(7L, 8L), List.of("o-1")));
        job.check();
        assertThat(imbalance()).isEqualTo(4);
    }

    /** An old "all good" must not hide that nobody can check any more. */
    @Test
    void aCheckThatFailsIsUnknownNotGood() {
        when(ledger.trialBalance()).thenReturn(books(0, List.of(), List.of()))
            .thenThrow(new DataAccessResourceFailureException("down"));
        job.check();
        job.check();
        assertThat(imbalance()).isNaN();
    }
}
