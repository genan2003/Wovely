package com.wovely.gateway;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * Where the search route's circuit breaker sends a request it can't serve (PLAN.md 8.2): a fast 503 with
 * {@value #HEADER}{@code : products}, which tells the SPA to run the same filters against {@code GET /api/products}.
 * The gateway does not translate one API into the other: that stays in the client, business rules in the services.
 */
@RestController
class SearchFallback {

    static final String HEADER = "X-Search-Fallback";

    @RequestMapping("/fallback/search")
    Mono<Void> search(ServerWebExchange exchange) {
        exchange.getResponse().getHeaders().set(HEADER, "products");
        exchange.getResponse().getHeaders().set("Retry-After", "15");
        return EdgeErrors.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "Search is temporarily unavailable");
    }
}
