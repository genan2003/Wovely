package com.wovely.search.controllers;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

import com.wovely.search.services.ReindexService;

/**
 * Full reindex with alias swap (PLAN.md 8.2): triggered by an admin through the gateway, or by another service /
 * an operator on {@code /internal/search/reindex} with the internal key (never reachable from the browser).
 * Runs in the background; poll the status. 409 while one is already running.
 */
@RestController
public class ReindexController {

    private final ReindexService reindex;

    public ReindexController(ReindexService reindex) {
        this.reindex = reindex;
    }

    @PostMapping("/api/admin/search/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReindexService.Status adminReindex() {
        return reindex.start("admin");
    }

    @GetMapping("/api/admin/search/reindex")
    public ReindexService.Status adminStatus() {
        return reindex.status();
    }

    @PostMapping("/internal/search/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReindexService.Status internalReindex() {
        return reindex.start("internal");
    }

    @GetMapping("/internal/search/reindex")
    public ReindexService.Status internalStatus() {
        return reindex.status();
    }
}
