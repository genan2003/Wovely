package com.wovely.wovely.checkout;

import java.time.Clock;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * {@code wovely.checkout.stuck}: checkouts unfinished for over ten minutes (PLAN.md 8.4). Recovery normally needs about
 * three, so a number above zero means it isn't getting through. Counted when metrics are exported; NaN without MongoDB.
 */
@Configuration
public class CheckoutMetricsConfig {

    static final Duration STUCK_AFTER = Duration.ofMinutes(10);

    @Bean
    MeterBinder stuckCheckouts(CheckoutStore store, Clock clock) {
        return registry -> Gauge.builder("wovely.checkout.stuck", () -> {
            try {
                return store.countUnfinished(clock.instant().minus(STUCK_AFTER));
            } catch (RuntimeException e) {
                return Double.NaN;
            }
        }).description("Checkouts unfinished for more than 10 minutes").register(registry);
    }
}
