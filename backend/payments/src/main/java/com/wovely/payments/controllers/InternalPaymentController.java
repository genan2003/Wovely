package com.wovely.payments.controllers;

import java.util.Map;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.payments.models.OrderPayment;
import com.wovely.payments.services.LedgerService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * What core asks for while a buyer waits (PLAN.md 8.4): hold an order's money, change the amount, undo it. Service key
 * only. Every call can be repeated safely.
 */
@RestController
@RequestMapping("/internal/payments")
public class InternalPaymentController {

    public record HoldRequest(@NotBlank @Size(max = 64) String orderNumber, @NotBlank @Size(max = 64) String buyerId,
            @NotBlank @Size(max = 64) String sellerId, @NotNull @Positive Long amountCents) {
    }

    /** @param operationId names this change of this order; repeating it changes nothing */
    public record HoldAmountRequest(@NotBlank @Size(max = 64) String operationId, @NotNull @Positive Long amountCents) {
    }

    public record TopUpRequest(@NotBlank @Size(max = 200) String operationKey, @NotBlank @Size(max = 64) String userId,
            @NotNull @Positive Long amountCents) {
    }

    private final LedgerService ledger;

    public InternalPaymentController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @PutMapping("/orders/{orderId}/hold")
    public OrderPayment hold(@PathVariable String orderId, @Valid @RequestBody HoldRequest r) {
        return ledger.hold(orderId, r.orderNumber(), r.buyerId(), r.sellerId(), r.amountCents()).answer();
    }

    @PutMapping("/orders/{orderId}/hold-amount")
    public OrderPayment changeHold(@PathVariable String orderId, @Valid @RequestBody HoldAmountRequest r) {
        return ledger.changeHold(orderId, "edit:" + orderId + ":" + r.operationId(), r.amountCents()).answer();
    }

    @PostMapping("/orders/{orderId}/void")
    public OrderPayment voidHold(@PathVariable String orderId) {
        return ledger.voidHold(orderId).answer();
    }

    /** Demo credit for seeded users. */
    @PostMapping("/top-ups")
    public Map<String, Long> topUp(@Valid @RequestBody TopUpRequest r) {
        return Map.of("balanceCents", ledger.topUp(r.userId(), r.amountCents(), r.operationKey()).answer());
    }
}
