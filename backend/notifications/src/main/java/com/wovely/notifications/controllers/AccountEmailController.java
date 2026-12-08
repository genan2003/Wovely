package com.wovely.notifications.controllers;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.notifications.payload.AccountEmailRequest;
import com.wovely.notifications.services.AccountEmailService;

import jakarta.validation.Valid;

/** Account emails for core (service key only, PLAN.md 9.1, ADR 0009 amendment). */
@RestController
@RequestMapping("/internal/emails")
public class AccountEmailController {

    private final AccountEmailService emails;

    public AccountEmailController(AccountEmailService emails) {
        this.emails = emails;
    }

    @PostMapping("/account")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void send(@Valid @RequestBody AccountEmailRequest request) {
        emails.send(request);
    }
}
