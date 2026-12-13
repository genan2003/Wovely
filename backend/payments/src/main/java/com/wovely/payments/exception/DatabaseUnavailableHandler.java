package com.wovely.payments.exception;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.wovely.common.error.ErrorBody;

import jakarta.servlet.http.HttpServletRequest;

/**
 * PostgreSQL is down, went away mid-transaction, or a lock took too long: 503 "try again". Usually the transaction was
 * rolled back, but if only the confirmation of a commit got lost the change is there, so the message doesn't promise
 * either. Repeating with the same operation key is safe in both cases.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DatabaseUnavailableHandler {

    private static final Logger log = LoggerFactory.getLogger(DatabaseUnavailableHandler.class);

    @ExceptionHandler({ PessimisticLockingFailureException.class, DataAccessResourceFailureException.class,
            CannotCreateTransactionException.class, TransactionSystemException.class })
    ResponseEntity<Map<String, Object>> unavailable(Exception e, HttpServletRequest request) {
        log.error("Ledger unavailable for {} {}", request.getMethod(), request.getRequestURI(), e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "2")
                .body(ErrorBody.of(HttpStatus.SERVICE_UNAVAILABLE,
                        "The wallet isn't available right now. Try again in a moment",
                        request.getRequestURI()));
    }
}
