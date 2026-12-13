package com.wovely.wovely.controllers;

import java.math.BigDecimal;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.error.ApiException;
import com.wovely.common.money.Money;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.payload.response.DisputeView;
import com.wovely.wovely.services.DisputeService;
import com.wovely.wovely.services.DisputeService.DisputePage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The admins' queue of disputes and their decisions (PLAN.md 9.2). */
@RestController
@RequestMapping("/api/admin/disputes")
@PreAuthorize("hasRole('ADMIN')")
public class DisputeAdminController {

    /** @param refundAmount RON for the buyer, only for SPLIT */
    public record DecisionRequest(@NotNull(message = "outcome must be REFUNDED, SELLER_PAID or SPLIT") EDisputeState outcome,
            BigDecimal refundAmount,
            @NotBlank(message = "explain the decision to both sides") @Size(max = 2000) String explanation) {
    }

    private final DisputeService disputes;

    public DisputeAdminController(DisputeService disputes) {
        this.disputes = disputes;
    }

    @GetMapping
    public DisputePage list(@RequestParam(required = false) EDisputeState state, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return disputes.page(state, page, size);
    }

    @PostMapping("/{orderId}/decision")
    public DisputeView decide(@PathVariable String orderId, @Valid @RequestBody DecisionRequest r) {
        if (!r.outcome().isFinal()) {
            throw ApiException.badRequest("outcome must be REFUNDED, SELLER_PAID or SPLIT");
        }
        Long cents = null;
        if (r.outcome() == EDisputeState.SPLIT) {
            try {
                cents = Money.centsOf(r.refundAmount());
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("refundAmount: " + e.getMessage());
            }
        }
        return disputes.decide(orderId, r.outcome(), cents, r.explanation());
    }
}
