package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;

import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;
import com.wovely.wovely.repository.EmailTokenRepository;

/** PLAN.md 9.1 — links carry a random token; only its hash is stored, and it works once. */
@ExtendWith(MockitoExtension.class)
class EmailTokenServiceTest {

    @Mock EmailTokenRepository repo;
    @Mock MongoTemplate mongo;
    @InjectMocks EmailTokenService service;

    @Test
    void issuesARandomTokenAndStoresOnlyItsHash() {
        String raw = service.issue("u-1", EEmailTokenPurpose.RESET_PASSWORD, "ana@wovely.test", Duration.ofMinutes(30));

        ArgumentCaptor<EmailToken> saved = ArgumentCaptor.forClass(EmailToken.class);
        verify(repo).save(saved.capture());
        EmailToken t = saved.getValue();
        assertThat(raw).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
        assertThat(t.getTokenHash()).isEqualTo(EmailTokenService.hash(raw)).isNotEqualTo(raw);
        assertThat(t.getPurpose()).isEqualTo(EEmailTokenPurpose.RESET_PASSWORD);
        assertThat(t.getEmail()).isEqualTo("ana@wovely.test");
        assertThat(t.getExpiresAt()).isBetween(Instant.now().plusSeconds(29 * 60), Instant.now().plusSeconds(31 * 60));
        assertThat(t.getUsedAt()).isNull();
    }

    @Test
    void aNewTokenReplacesTheUnusedOnesOfThatPurpose() {
        service.issue("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "ana@wovely.test", Duration.ofHours(24));
        verify(repo).deleteByUserIdAndPurposeAndUsedAtIsNull("u-1", EEmailTokenPurpose.VERIFY_EMAIL);
    }

    @Test
    void twoTokensAreNeverTheSame() {
        String a = service.issue("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "a@x.test", Duration.ofHours(1));
        String b = service.issue("u-1", EEmailTokenPurpose.VERIFY_EMAIL, "a@x.test", Duration.ofHours(1));
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void consumingLooksUpTheHashAndMarksItUsedInOneStep() {
        EmailToken stored = new EmailToken();
        when(mongo.findAndModify(any(Query.class), any(UpdateDefinition.class), any(FindAndModifyOptions.class),
                eq(EmailToken.class))).thenReturn(stored);

        Optional<EmailToken> got = service.consume("raw-token", EEmailTokenPurpose.VERIFY_EMAIL);

        assertThat(got).containsSame(stored);
        ArgumentCaptor<Query> q = ArgumentCaptor.forClass(Query.class);
        verify(mongo).findAndModify(q.capture(), any(UpdateDefinition.class), any(FindAndModifyOptions.class),
                eq(EmailToken.class));
        org.bson.Document query = q.getValue().getQueryObject();
        assertThat(query.get("tokenHash")).isEqualTo(EmailTokenService.hash("raw-token"));
        assertThat(query.get("purpose")).isEqualTo("VERIFY_EMAIL");
        assertThat(query).containsKeys("usedAt", "expiresAt");
        assertThat(query.get("usedAt")).isNull();
    }

    @Test
    void blankTokensNeverReachTheDatabase() {
        assertThat(service.consume(" ", EEmailTokenPurpose.VERIFY_EMAIL)).isEmpty();
        assertThat(service.consume(null, EEmailTokenPurpose.VERIFY_EMAIL)).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(mongo);
    }
}
