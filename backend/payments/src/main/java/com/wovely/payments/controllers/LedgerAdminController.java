package com.wovely.payments.controllers;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.payments.models.TrialBalance;
import com.wovely.payments.services.LedgerService;

/** Lets an admin check that the books are right (PLAN.md 8.4). */
@RestController
@RequestMapping("/api/admin/payments")
public class LedgerAdminController {

    private final LedgerService ledger;

    public LedgerAdminController(LedgerService ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/trial-balance")
    public TrialBalance trialBalance() {
        return ledger.trialBalance();
    }
}
