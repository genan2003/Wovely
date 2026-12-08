package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.wovely.common.error.ApiException;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.payload.PreferencesRequest;
import com.wovely.notifications.repository.PreferencesRepository;

class PreferencesServiceTest {

    @org.junit.jupiter.api.Nested
    class Defaults {
        @Test
        void everythingInAppAndByEmailExceptChatWhichIsInAppPlusADigestInRomanian() {
            NotificationPreferences p = NotificationPreferences.defaults("u-1");
            assertThat(p.getLanguage()).isEqualTo("ro");
            assertThat(p.isChatDigest()).isTrue();
            assertThat(p.allows(ENotificationType.ORDER_UPDATE, EChannel.EMAIL)).isTrue();
            assertThat(p.allows(ENotificationType.CHAT, EChannel.IN_APP)).isTrue();
            assertThat(p.allows(ENotificationType.CHAT, EChannel.EMAIL)).isFalse();
        }

        @Test
        void accountEmailCannotBeSwitchedOff() {
            NotificationPreferences p = NotificationPreferences.defaults("u-1");
            p.getChannels().put(ENotificationType.ACCOUNT, EnumSet.noneOf(EChannel.class));
            assertThat(p.allows(ENotificationType.ACCOUNT, EChannel.EMAIL)).isTrue();
            assertThat(p.allows(ENotificationType.ACCOUNT, EChannel.IN_APP)).isFalse();
        }
    }

    @ExtendWith(MockitoExtension.class)
    @org.junit.jupiter.api.Nested
    class Updates {
        @Mock PreferencesRepository repo;
        @InjectMocks PreferencesService service;

        @Test
        void unsavedUsersGetTheDefaults() {
            when(repo.findById("u-1")).thenReturn(Optional.empty());
            assertThat(service.get("u-1").getLanguage()).isEqualTo("ro");
        }

        @Test
        void anUpdateKeepsWhatItDoesNotMention() {
            when(repo.findById("u-1")).thenReturn(Optional.empty());
            when(repo.save(any(NotificationPreferences.class))).thenAnswer(inv -> inv.getArgument(0));

            NotificationPreferences p = service.update("u-1", new PreferencesRequest("en",
                    Map.of(ENotificationType.ORDER_UPDATE, Set.of(EChannel.IN_APP)), false));

            assertThat(p.getLanguage()).isEqualTo("en");
            assertThat(p.isChatDigest()).isFalse();
            assertThat(p.allows(ENotificationType.ORDER_UPDATE, EChannel.EMAIL)).isFalse();
            assertThat(p.allows(ENotificationType.RETURN_UPDATE, EChannel.EMAIL)).isTrue();
        }

        @Test
        void anUnsupportedLanguageIs400() {
            assertThatThrownBy(() -> service.update("u-1", new PreferencesRequest("de", null, null)))
                    .isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
        }

        @Test
        void turningOffAccountEmailsIs400() {
            assertThatThrownBy(() -> service.update("u-1", new PreferencesRequest(null,
                    Map.of(ENotificationType.ACCOUNT, Set.of(EChannel.IN_APP)), null)))
                    .isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
        }
    }
}
