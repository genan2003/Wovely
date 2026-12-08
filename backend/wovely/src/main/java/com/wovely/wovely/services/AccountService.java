package com.wovely.wovely.services;

import java.time.Duration;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.AccountMailClient;
import com.wovely.wovely.clients.AccountMailClient.Kind;
import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.UserRepository;

/**
 * Email verification, password reset and change of email (PLAN.md 9.1). Links are single use; tokens are never logged.
 */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    static final Duration VERIFY_TTL = Duration.ofHours(24);
    static final Duration RESET_TTL = Duration.ofMinutes(30);
    static final String BAD_LINK = "This link is invalid or has expired. Ask for a new one.";

    private final UserRepository users;
    private final EmailTokenService tokens;
    private final AccountMailClient mail;
    private final PasswordEncoder encoder;
    private final RefreshTokenService refreshTokens;
    private final Executor background;

    public AccountService(UserRepository users, EmailTokenService tokens, AccountMailClient mail,
            PasswordEncoder encoder, RefreshTokenService refreshTokens,
            @Qualifier("accountMailExecutor") Executor background) {
        this.users = users;
        this.tokens = tokens;
        this.mail = mail;
        this.encoder = encoder;
        this.refreshTokens = refreshTokens;
        this.background = background;
    }

    /** Emails a verification link (24 h) to the user's address. A mail outage is logged, never thrown. */
    public void sendVerification(User user) {
        send(user.getId(), user.getEmail(), Kind.VERIFY_EMAIL,
                tokens.issue(user.getId(), EEmailTokenPurpose.VERIFY_EMAIL, user.getEmail(), VERIFY_TTL));
    }

    public void resendVerification(String userId) {
        User user = require(userId);
        if (user.isEmailVerified()) {
            throw ApiException.conflict("Your email address is already confirmed");
        }
        sendVerification(user);
    }

    /**
     * Confirms the address the link was sent to. For a change of email that address becomes the account's email, unless
     * someone registered it meanwhile (409, the old address stays).
     */
    public User verifyEmail(String rawToken) {
        EmailToken t = tokens.consume(rawToken, EEmailTokenPurpose.VERIFY_EMAIL)
                .orElseThrow(() -> ApiException.badRequest(BAD_LINK));
        User user = require(t.getUserId());
        if (!t.getEmail().equalsIgnoreCase(user.getEmail())) {
            if (Boolean.TRUE.equals(users.existsByEmail(t.getEmail()))) {
                throw ApiException.conflict("Another account uses " + t.getEmail() + " now");
            }
            user.setEmail(t.getEmail());
        }
        user.setPendingEmail(null);
        user.setEmailVerified(true);
        return users.save(user);
    }

    /**
     * Always returns at once and the same way: the lookup and the email happen off the request thread, so neither the
     * answer nor its timing tells whether the address has an account.
     */
    public void forgotPassword(String email) {
        String address = normalise(email);
        background.execute(() -> users.findByEmail(address).ifPresent(user -> send(user.getId(), user.getEmail(),
                Kind.RESET_PASSWORD,
                tokens.issue(user.getId(), EEmailTokenPurpose.RESET_PASSWORD, user.getEmail(), RESET_TTL))));
    }

    /** Sets the password, signs the user out everywhere, and counts as proof of the inbox. */
    public void resetPassword(String rawToken, String newPassword) {
        EmailToken t = tokens.consume(rawToken, EEmailTokenPurpose.RESET_PASSWORD)
                .orElseThrow(() -> ApiException.badRequest(BAD_LINK));
        User user = require(t.getUserId());
        user.setPassword(encoder.encode(newPassword));
        if (t.getEmail() != null && t.getEmail().equalsIgnoreCase(user.getEmail())) {
            user.setEmailVerified(true);
        }
        users.save(user);
        refreshTokens.revokeAll(user.getId());
    }

    /** Sends a confirmation link to {@code newEmail}; the account keeps its address until that link is used. */
    public void requestEmailChange(String userId, String currentPassword, String newEmail) {
        User user = require(userId);
        if (currentPassword == null || !encoder.matches(currentPassword, user.getPassword())) {
            throw ApiException.badRequest("Your current password is not correct");
        }
        String address = normalise(newEmail);
        if (address.equalsIgnoreCase(user.getEmail())) {
            throw ApiException.badRequest("That is already your email address");
        }
        user.setPendingEmail(address);
        users.save(user);
        send(user.getId(), address, Kind.CHANGE_EMAIL,
                tokens.issue(user.getId(), EEmailTokenPurpose.VERIFY_EMAIL, address, VERIFY_TTL));
    }

    private void send(String userId, String to, Kind kind, String token) {
        try {
            mail.send(userId, to, kind, token);
        } catch (RuntimeException e) {
            log.warn("{} email for user {} not sent: {}", kind, userId, e.getMessage());
        }
    }

    private User require(String userId) {
        return users.findById(userId).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    private static String normalise(String email) {
        return email == null ? "" : email.strip();
    }
}
