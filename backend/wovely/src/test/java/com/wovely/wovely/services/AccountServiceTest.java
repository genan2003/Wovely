package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.web.client.ResourceAccessException;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.clients.AccountMailClient;
import com.wovely.wovely.clients.AccountMailClient.Kind;
import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.UserRepository;

/** PLAN.md 9.1 — verification, password reset and change of email. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountServiceTest {

    @Mock UserRepository users;
    @Mock EmailTokenService tokens;
    @Mock AccountMailClient mail;
    @Mock RefreshTokenService refreshTokens;
    AccountService service;
    User ana;

    @BeforeEach
    void setUp() {
        service = new AccountService(users, tokens, mail, NoOpPasswordEncoder.getInstance(), refreshTokens, Runnable::run);
        ana = new User("ana", "ana@wovely.test", "old-secret");
        ana.setId("u-1");
        ana.setEmailVerified(false);
        when(users.findById("u-1")).thenReturn(Optional.of(ana));
        when(users.findByEmail("ana@wovely.test")).thenReturn(Optional.of(ana));
        when(users.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(tokens.issue(anyString(), any(), anyString(), any())).thenReturn("tok");
    }

    private static EmailToken token(String userId, EEmailTokenPurpose purpose, String email) {
        EmailToken t = new EmailToken();
        t.setUserId(userId);
        t.setPurpose(purpose);
        t.setEmail(email);
        return t;
    }

    @Test
    void newAccountsGetAVerificationLinkValidFor24Hours() {
        service.sendVerification(ana);
        verify(tokens).issue("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "ana@wovely.test", Duration.ofHours(24));
        verify(mail).send("u-1", "ana@wovely.test", Kind.VERIFY_EMAIL, "tok");
    }

    @Test
    void aMailOutageNeverBreaksSignup() {
        doThrow(new ResourceAccessException("down")).when(mail).send(anyString(), anyString(), any(), anyString());
        service.sendVerification(ana); // no exception: the user can ask for the link again
    }

    @Test
    void verifyingMarksTheAddressVerified() {
        when(tokens.consume("tok", EEmailTokenPurpose.VERIFY_EMAIL))
                .thenReturn(Optional.of(token("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "ana@wovely.test")));

        User u = service.verifyEmail("tok");

        assertThat(u.isEmailVerified()).isTrue();
        assertThat(u.getEmail()).isEqualTo("ana@wovely.test");
    }

    @Test
    void anUnknownUsedOrExpiredLinkIs400() {
        when(tokens.consume(anyString(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.verifyEmail("nope")).isInstanceOf(ApiException.class)
                .extracting("status").hasToString("400 BAD_REQUEST");
        assertThatThrownBy(() -> service.resetPassword("nope", "new-secret")).isInstanceOf(ApiException.class)
                .extracting("status").hasToString("400 BAD_REQUEST");
        verify(users, never()).save(any());
    }

    @Test
    void resendingForAVerifiedAccountIs409() {
        ana.setEmailVerified(true);
        assertThatThrownBy(() -> service.resendVerification("u-1")).isInstanceOf(ApiException.class)
                .extracting("status").hasToString("409 CONFLICT");
    }

    @Test
    void forgotPasswordMailsKnownAddressesWithA30MinuteLink() {
        service.forgotPassword("  ana@wovely.test ");
        verify(tokens).issue("u-1", EEmailTokenPurpose.RESET_PASSWORD, "ana@wovely.test", Duration.ofMinutes(30));
        verify(mail).send("u-1", "ana@wovely.test", Kind.RESET_PASSWORD, "tok");
    }

    @Test
    void forgotPasswordForAnUnknownAddressDoesNothingVisible() {
        when(users.findByEmail("ghost@wovely.test")).thenReturn(Optional.empty());
        service.forgotPassword("ghost@wovely.test");
        verify(tokens, never()).issue(anyString(), any(), anyString(), any());
        verify(mail, never()).send(anyString(), anyString(), any(), anyString());
    }

    @Test
    void resettingSetsThePasswordSignsOutEverywhereAndProvesTheInbox() {
        when(tokens.consume("tok", EEmailTokenPurpose.RESET_PASSWORD))
                .thenReturn(Optional.of(token("u-1", EEmailTokenPurpose.RESET_PASSWORD, "ana@wovely.test")));

        service.resetPassword("tok", "new-secret");

        assertThat(ana.getPassword()).isEqualTo("new-secret");
        assertThat(ana.isEmailVerified()).isTrue();
        verify(users).save(ana);
        verify(refreshTokens).revokeAll("u-1");
    }

    @Test
    void changingEmailNeedsTheCurrentPassword() {
        assertThatThrownBy(() -> service.requestEmailChange("u-1", "wrong", "new@wovely.test"))
                .isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
        verify(mail, never()).send(anyString(), anyString(), any(), anyString());
    }

    @Test
    void changingToTheSameAddressIs400() {
        assertThatThrownBy(() -> service.requestEmailChange("u-1", "old-secret", "ANA@wovely.test "))
                .isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
    }

    @Test
    void aNewAddressIsOnlyPendingUntilItsLinkIsUsed() {
        ana.setEmailVerified(true);
        service.requestEmailChange("u-1", "old-secret", " new@wovely.test ");

        assertThat(ana.getEmail()).isEqualTo("ana@wovely.test");
        assertThat(ana.getPendingEmail()).isEqualTo("new@wovely.test");
        verify(tokens).issue("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "new@wovely.test", Duration.ofHours(24));
        verify(mail).send("u-1", "new@wovely.test", Kind.CHANGE_EMAIL, "tok");
    }

    @Test
    void usingTheLinkSwitchesTheAddress() {
        ana.setPendingEmail("new@wovely.test");
        when(tokens.consume("tok", EEmailTokenPurpose.VERIFY_EMAIL))
                .thenReturn(Optional.of(token("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "new@wovely.test")));
        when(users.existsByEmail("new@wovely.test")).thenReturn(false);

        User u = service.verifyEmail("tok");

        assertThat(u.getEmail()).isEqualTo("new@wovely.test");
        assertThat(u.getPendingEmail()).isNull();
        assertThat(u.isEmailVerified()).isTrue();
    }

    @Test
    void anAddressTakenMeanwhileIs409AndTheOldOneStays() {
        when(tokens.consume("tok", EEmailTokenPurpose.VERIFY_EMAIL))
                .thenReturn(Optional.of(token("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "taken@wovely.test")));
        when(users.existsByEmail("taken@wovely.test")).thenReturn(true);

        assertThatThrownBy(() -> service.verifyEmail("tok")).isInstanceOf(ApiException.class)
                .extracting("status").hasToString("409 CONFLICT");
        assertThat(ana.getEmail()).isEqualTo("ana@wovely.test");
        verify(users, never()).save(eq(ana));
    }
}
