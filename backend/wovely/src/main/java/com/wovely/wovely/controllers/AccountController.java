package com.wovely.wovely.controllers;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.wovely.security.services.UserDetailsImpl;
import com.wovely.wovely.services.AccountService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The signed-in user's own email address (PLAN.md 9.1). The gateway limits these routes like forgot-password. */
@RestController
@RequestMapping("/api/user/me")
public class AccountController {

    public record EmailChangeRequest(@NotBlank @Email @Size(max = 50) String newEmail, @NotBlank String currentPassword) {
    }

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping("/verification-email")
    public ResponseEntity<Map<String, String>> resendVerification(@AuthenticationPrincipal UserDetailsImpl me) {
        accounts.resendVerification(me.getId());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("message", "We have sent you a new link"));
    }

    /** Sends a link to the new address; the account keeps the old one until that link is used. */
    @PostMapping("/email")
    public ResponseEntity<Map<String, String>> changeEmail(@AuthenticationPrincipal UserDetailsImpl me,
            @Valid @RequestBody EmailChangeRequest request) {
        accounts.requestEmailChange(me.getId(), request.currentPassword(), request.newEmail());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("message",
                "Check " + request.newEmail().strip() + " for a link to confirm your new address"));
    }
}
