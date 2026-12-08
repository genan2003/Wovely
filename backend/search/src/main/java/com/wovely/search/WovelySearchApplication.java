package com.wovely.search;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Search service (PLAN.md 8.2, ADR 0007): an OpenSearch read model of the catalog, fed by products'
 * {@code ProductChanged} and inventory's {@code StockChanged} events, with facets, typo tolerance and "near me".
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class WovelySearchApplication {

    public static void main(String[] args) {
        SpringApplication.run(WovelySearchApplication.class, args);
    }
}
