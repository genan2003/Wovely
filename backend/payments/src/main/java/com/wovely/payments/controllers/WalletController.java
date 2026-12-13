package com.wovely.payments.controllers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.error.ApiException;
import com.wovely.common.money.Money;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.payments.models.WalletLine;
import com.wovely.payments.services.LedgerService;
import com.wovely.payments.services.LedgerService.Result;

import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** The caller's own demo wallet (PLAN.md 3.7, 8.4). No user id in the path → no IDOR surface. */
@RestController
@RequestMapping("/api/wallet")
public class WalletController {

    static final long MAX_TOP_UP_CENTS = 500_000;
    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z0-9_-]{16,128}");

    /** Only an amount: card numbers are never accepted or stored. */
    public record TopUpRequest(@NotNull(message = "amount is required") BigDecimal amount) {
    }

    private final LedgerService ledger;

    public WalletController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @GetMapping
    public Map<String, Object> balance(@AuthenticationPrincipal JwtPrincipal me) {
        return view(ledger.balanceCents(me.userId()));
    }

    @GetMapping("/transactions")
    public List<WalletLine> transactions(@RequestParam(defaultValue = "20") int limit,
            @AuthenticationPrincipal JwtPrincipal me) {
        return ledger.lines(me.userId(), limit);
    }

    /** The key makes a repeat safe (PLAN.md 10.4): it gets the first answer and {@code Idempotency-Replayed: true}. */
    @PostMapping("/top-up")
    public ResponseEntity<Map<String, Object>> topUp(
            @Parameter(description = "Makes the request safe to repeat: the same key and amount are credited once")
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody TopUpRequest request, @AuthenticationPrincipal JwtPrincipal me) {
        if (key != null && !VALID_KEY.matcher(key).matches()) {
            throw ApiException.badRequest("Idempotency-Key must be 16 to 128 letters, digits, '-' or '_' (a UUID works)");
        }
        String operation = "topup:" + me.userId() + ":" + (key != null ? key : UUID.randomUUID());
        Result<Long> result = ledger.topUp(me.userId(), cents(request.amount()), operation);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (result.replayed()) {
            response.header("Idempotency-Replayed", "true");
        }
        return response.body(view(result.answer()));
    }

    private static long cents(BigDecimal amount) {
        if (amount.signum() <= 0 || amount.compareTo(BigDecimal.valueOf(MAX_TOP_UP_CENTS, 2)) > 0) {
            throw ApiException.badRequest("amount must be between 0.01 and 5000");
        }
        try {
            return Money.centsOf(amount);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    private static Map<String, Object> view(long cents) {
        return Map.of("balanceCents", cents, "balance", Money.toDecimal(cents), "currency", "RON");
    }
}
