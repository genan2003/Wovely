package com.wovely.payments.controllers;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.payments.services.ImportService;
import com.wovely.payments.services.ImportService.CheckResult;
import com.wovely.payments.services.ImportService.ExpectedOrder;
import com.wovely.payments.services.ImportService.ExpectedWallet;
import com.wovely.payments.services.ImportService.OldTransaction;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** One-off handover of the old wallet, driven by core at start-up (PLAN.md 8.4). Service key only. */
@RestController
@RequestMapping("/internal/payments/import")
public class ImportController {

    public record CheckRequest(@NotNull @Size(max = 1000) List<@Valid ExpectedWallet> wallets,
            @NotNull @Size(max = 1000) List<@Valid ExpectedOrder> orders) {
    }

    private final ImportService imports;

    public ImportController(ImportService imports) {
        this.imports = imports;
    }

    @PostMapping("/start")
    public Map<String, Boolean> start() {
        return Map.of("finished", imports.start());
    }

    @PostMapping("/transactions")
    public Map<String, Integer> transactions(@RequestBody List<OldTransaction> batch) {
        imports.transactions(batch);
        return Map.of("received", batch.size());
    }

    @PostMapping("/check")
    public CheckResult check(@Valid @RequestBody CheckRequest r) {
        return imports.check(r.wallets(), r.orders());
    }

    @PostMapping("/finish")
    public Map<String, Boolean> finish() {
        imports.finish();
        return Map.of("finished", true);
    }
}
