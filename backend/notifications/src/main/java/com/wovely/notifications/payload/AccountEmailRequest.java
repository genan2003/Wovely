package com.wovely.notifications.payload;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Core asks for an account email (PLAN.md 9.1). {@code to} is explicit because a change of email goes to the new
 * address, which is not the account's yet. {@code token} is single use; it is put in the link and never stored here.
 */
public record AccountEmailRequest(@NotBlank String userId, @NotBlank @Email String to, @NotNull Kind kind,
        @NotBlank String token) {

    public enum Kind { VERIFY_EMAIL, CHANGE_EMAIL, RESET_PASSWORD }

    @Override
    public String toString() { // never log the token
        return "AccountEmailRequest[userId=" + userId + ", kind=" + kind + "]";
    }
}
