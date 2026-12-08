package com.wovely.search.exception;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.wovely.common.error.ErrorBody;
import com.wovely.search.index.OpenSearchHttp;

import jakarta.servlet.http.HttpServletRequest;

/**
 * OpenSearch failures (PLAN.md 8.2): unreachable or no index yet is a 503 the SPA answers by falling back to the
 * products catalog; OpenSearch's own messages are logged, never returned. Everything else goes to the shared
 * {@code GlobalExceptionHandler}.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SearchExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(SearchExceptionHandler.class);

    @ExceptionHandler(OpenSearchHttp.OpenSearchException.class)
    ResponseEntity<Map<String, Object>> openSearch(OpenSearchHttp.OpenSearchException e, HttpServletRequest req) {
        log.warn("Search unavailable on {}: {}", req.getRequestURI(), e.getMessage());
        HttpStatus status = HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status)
                .header("Retry-After", "5")
                .body(ErrorBody.of(status, "Search is temporarily unavailable", req.getRequestURI()));
    }
}
