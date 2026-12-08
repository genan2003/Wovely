package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.client.ResourceAccessException;

import com.wovely.notifications.clients.UserContactClient;
import com.wovely.notifications.clients.UserContactClient.Contact;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.payload.AccountEmailRequest;
import com.wovely.notifications.payload.AccountEmailRequest.Kind;

/** PLAN.md 9.1 — account emails: the right link, the reader's language, whatever the notification settings. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AccountEmailServiceTest {

    @Mock PreferencesService preferences;
    @Mock UserContactClient contacts;
    @Mock EmailSender email;
    AccountEmailService service;

    @BeforeEach
    void setUp() {
        service = new AccountEmailService(preferences, contacts, email, new MessageTexts());
        when(preferences.get("u-1")).thenReturn(NotificationPreferences.defaults("u-1"));
        when(contacts.find("u-1")).thenReturn(Optional.of(new Contact("u-1", "ana", "ana@wovely.test", "Ana Pop")));
    }

    private String link(Kind kind, String token) {
        service.send(new AccountEmailRequest("u-1", "ana@wovely.test", kind, token));
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(email).sendAccount(eq("ana@wovely.test"), eq("Ana Pop"), anyString(),
                org.mockito.ArgumentMatchers.any(MessageTexts.Rendered.class), link.capture(), anyString());
        return link.getValue();
    }

    @Test
    void verificationLinksOpenTheVerifyPage() {
        assertThat(link(Kind.VERIFY_EMAIL, "abc_-1")).isEqualTo("/verify-email?token=abc_-1");
    }

    @Test
    void aChangeOfEmailUsesTheSamePage() {
        assertThat(link(Kind.CHANGE_EMAIL, "xyz")).isEqualTo("/verify-email?token=xyz");
    }

    @Test
    void resetLinksOpenTheResetPage() {
        assertThat(link(Kind.RESET_PASSWORD, "r+/=")).isEqualTo("/reset-password?token=r%2B%2F%3D");
    }

    @Test
    void writtenInTheReadersLanguage() {
        NotificationPreferences en = NotificationPreferences.defaults("u-1");
        en.setLanguage("en");
        when(preferences.get("u-1")).thenReturn(en);
        service.send(new AccountEmailRequest("u-1", "ana@wovely.test", Kind.RESET_PASSWORD, "t"));
        ArgumentCaptor<MessageTexts.Rendered> text = ArgumentCaptor.forClass(MessageTexts.Rendered.class);
        verify(email).sendAccount(anyString(), anyString(), eq("en"), text.capture(), anyString(), anyString());
        assertThat(text.getValue().title()).isEqualTo("Choose a new password");
    }

    @Test
    void sentEvenToPeopleWhoTurnedOffEveryEmail() {
        NotificationPreferences off = NotificationPreferences.defaults("u-1");
        for (ENotificationType t : ENotificationType.values()) {
            off.getChannels().put(t, EnumSet.noneOf(EChannel.class));
        }
        when(preferences.get("u-1")).thenReturn(off);
        assertThat(link(Kind.VERIFY_EMAIL, "t")).isNotBlank();
    }

    @Test
    void aMissingNameIsNoReasonToWithholdTheLink() {
        when(contacts.find("u-1")).thenThrow(new ResourceAccessException("core down"));
        service.send(new AccountEmailRequest("u-1", "ana@wovely.test", Kind.VERIFY_EMAIL, "t"));
        verify(email).sendAccount(eq("ana@wovely.test"), eq(null), anyString(),
                org.mockito.ArgumentMatchers.any(MessageTexts.Rendered.class), anyString(), anyString());
    }
}
