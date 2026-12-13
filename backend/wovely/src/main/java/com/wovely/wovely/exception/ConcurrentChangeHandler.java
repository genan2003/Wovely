package com.wovely.wovely.exception;

import java.util.Map;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.wovely.common.error.ErrorBody;

import jakarta.servlet.http.HttpServletRequest;

/** Somebody else changed the order between this request's read and its write (PLAN.md 8.4). Nothing was saved. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ConcurrentChangeHandler {

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<Map<String, Object>> changed(OptimisticLockingFailureException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ErrorBody.of(HttpStatus.CONFLICT,
                "This order just changed. Reload and try again", request.getRequestURI()));
    }
}
