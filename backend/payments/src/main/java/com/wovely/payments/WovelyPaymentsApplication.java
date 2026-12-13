package com.wovely.payments;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Payments service (PLAN.md 8.4, ADR 0010): the only owner of wallet money. Every movement is a balanced entry in a
 * PostgreSQL double-entry ledger.
 */
@SpringBootApplication
@EnableScheduling
public class WovelyPaymentsApplication {

    public static void main(String[] args) {
        SpringApplication.run(WovelyPaymentsApplication.class, args);
    }
}
