package com.wovely.wovely.services;

import java.util.Locale;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Checkout outcomes (PLAN.md 10.1): counter {@code wovely.checkout} with tag {@code outcome}, for the success-rate panel
 * of the business dashboard. Exactly one outcome is recorded per checkout attempt.
 */
@Component
public class CheckoutMetrics {

    public static final String NAME = "wovely.checkout";

    public enum Outcome { SUCCESS, OUT_OF_STOCK, INSUFFICIENT_FUNDS, REJECTED, ERROR }

    /** Where a checkout was when it failed: a 409 means "out of stock" while reserving and "can't pay" while paying. */
    public enum Phase { VALIDATING, RESERVING_STOCK, PAYING }

    private final MeterRegistry registry;

    public CheckoutMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void record(Outcome outcome) {
        Counter.builder(NAME).tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .description("Checkout attempts by outcome").register(registry).increment();
    }

    /** The outcome of a checkout that threw {@code failure} during {@code phase}. */
    public static Outcome outcomeOf(RuntimeException failure, Phase phase) {
        if (!(failure instanceof ApiException api) || api.getStatus().is5xxServerError()) {
            return Outcome.ERROR;
        }
        if (api.getStatus() == HttpStatus.CONFLICT && phase == Phase.RESERVING_STOCK) {
            return Outcome.OUT_OF_STOCK;
        }
        if (api.getStatus() == HttpStatus.CONFLICT && phase == Phase.PAYING) {
            return Outcome.INSUFFICIENT_FUNDS;
        }
        return Outcome.REJECTED;
    }
}
