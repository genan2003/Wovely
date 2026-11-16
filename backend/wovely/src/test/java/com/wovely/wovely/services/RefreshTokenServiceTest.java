package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.models.RefreshToken;
import com.wovely.wovely.repository.RefreshTokenRepository;

/** PLAN.md 2.9 / 11.2 — opaque, hashed, rotating refresh tokens bound to a CSRF token. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RefreshTokenServiceTest {

    private static final long GRACE_MS = 10_000;

    @Mock RefreshTokenRepository repository;
    @Mock MongoTemplate mongo;
    RefreshTokenService service;

    @BeforeEach
    void setUp() {
        service = new RefreshTokenService(repository, mongo, 60_000, GRACE_MS);
        when(repository.save(any(RefreshToken.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private RefreshToken stored(String raw, String csrf, Instant expiresAt) {
        RefreshToken t = new RefreshToken(RefreshTokenService.hash(raw), "u-1",
                csrf == null ? null : RefreshTokenService.hash(csrf), expiresAt);
        when(repository.findByTokenHash(RefreshTokenService.hash(raw))).thenReturn(Optional.of(t));
        return t;
    }

    private RefreshToken live(String raw, String csrf) {
        return stored(raw, csrf, Instant.now().plusSeconds(60));
    }

    private void claimSucceeds(RefreshToken t) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(RefreshToken.class))).thenReturn(t);
    }

    @Test
    void onlyHashesAreStored() {
        var session = service.issue("u-1");
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getTokenHash()).isEqualTo(RefreshTokenService.hash(session.refreshToken()));
        assertThat(saved.getValue().getCsrfHash()).isEqualTo(RefreshTokenService.hash(session.csrfToken()));
        assertThat(saved.getValue().getUserId()).isEqualTo("u-1");
        assertThat(session.refreshToken()).hasSizeGreaterThanOrEqualTo(40).isNotEqualTo(session.csrfToken());
        assertThat(session.csrfToken()).hasSizeGreaterThanOrEqualTo(40);
    }

    @Test
    void rotationSpendsTheOldTokenAtomicallyAndIssuesANewPair() {
        RefreshToken old = live("raw", "csrf");
        claimSucceeds(old);

        var rotation = service.rotate("raw", "csrf").orElseThrow();

        assertThat(rotation.userId()).isEqualTo("u-1");
        assertThat(rotation.session().refreshToken()).isNotEqualTo("raw");
        assertThat(rotation.session().csrfToken()).isNotEqualTo("csrf");
        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongo).findAndModify(query.capture(), update.capture(), eq(RefreshToken.class));
        assertThat(query.getValue().getQueryObject())
            .containsEntry("tokenHash", old.getTokenHash()).containsEntry("revoked", false);
        assertThat(update.getValue().getUpdateObject().get("$set", org.bson.Document.class))
            .containsEntry("revoked", true)
            .containsEntry("replacedBy", RefreshTokenService.hash(rotation.session().refreshToken()))
            .containsKey("rotatedAt");
    }

    @Test
    void missingCsrfTokenIsForbiddenAndChangesNothing() {
        live("raw", "csrf");
        for (String csrf : new String[] { null, "", "wrong" }) {
            assertThatThrownBy(() -> service.rotate("raw", csrf))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        }
        verify(mongo, never()).findAndModify(any(Query.class), any(Update.class), eq(RefreshToken.class));
        verify(repository, never()).findByUserIdAndRevokedFalse(any());
    }

    @Test
    void aForgedRequestWithASpentTokenDoesNotSignTheVictimOutEverywhere() {
        RefreshToken spent = live("raw", "csrf");
        spent.setRevoked(true);
        assertThatThrownBy(() -> service.rotate("raw", null)).isInstanceOf(ApiException.class);
        verify(repository, never()).findByUserIdAndRevokedFalse(any());
    }

    @Test
    void tokensIssuedBeforeCsrfBindingAreRefused() {
        live("legacy", null);
        assertThatThrownBy(() -> service.rotate("legacy", "anything")).isInstanceOf(ApiException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        stored("raw", "csrf", Instant.now().minusSeconds(1));
        assertThat(service.rotate("raw", "csrf")).isEmpty();
    }

    @Test
    void reusingARotatedTokenAfterTheGraceWindowRevokesAllTokensOfTheUser() {
        RefreshToken reused = live("raw", "csrf");
        reused.setRevoked(true);
        reused.setRotatedAt(Instant.now().minusMillis(GRACE_MS + 1_000));
        reused.setReplacedBy("next");
        RefreshToken other = new RefreshToken("h2", "u-1", "c2", Instant.now().plusSeconds(60));
        when(repository.findByUserIdAndRevokedFalse("u-1")).thenReturn(List.of(other));

        assertThat(service.rotate("raw", "csrf")).isEmpty();
        assertThat(other.isRevoked()).isTrue();
    }

    @Test
    void reusingASignedOutTokenRevokesAllTokensOfTheUser() {
        RefreshToken signedOut = live("raw", "csrf");
        signedOut.setRevoked(true); // revoked without rotatedAt = sign-out / ban
        when(repository.findByUserIdAndRevokedFalse("u-1")).thenReturn(List.of());

        assertThat(service.rotate("raw", "csrf")).isEmpty();
        verify(repository).findByUserIdAndRevokedFalse("u-1");
    }

    @Test
    void aConcurrentReuseInsideTheGraceWindowGetsItsOwnSession() {
        RefreshToken spent = live("raw", "csrf");
        spent.setRevoked(true);
        spent.setRotatedAt(Instant.now().minusMillis(500));
        spent.setReplacedBy("successor");
        when(repository.findByTokenHash("successor"))
            .thenReturn(Optional.of(new RefreshToken("successor", "u-1", "c", Instant.now().plusSeconds(60))));

        var rotation = service.rotate("raw", "csrf").orElseThrow();

        assertThat(rotation.userId()).isEqualTo("u-1");
        verify(repository, never()).findByUserIdAndRevokedFalse(any());
    }

    @Test
    void theGraceWindowClosesOnceTheSuccessorIsSignedOut() {
        RefreshToken spent = live("raw", "csrf");
        spent.setRevoked(true);
        spent.setRotatedAt(Instant.now().minusMillis(500));
        spent.setReplacedBy("successor");
        RefreshToken successor = new RefreshToken("successor", "u-1", "c", Instant.now().plusSeconds(60));
        successor.setRevoked(true);
        when(repository.findByTokenHash("successor")).thenReturn(Optional.of(successor));
        when(repository.findByUserIdAndRevokedFalse("u-1")).thenReturn(List.of());

        assertThat(service.rotate("raw", "csrf")).isEmpty();
        verify(repository).findByUserIdAndRevokedFalse("u-1");
    }

    @Test
    void losingTheRotationRaceIsTreatedAsAConcurrentReuse() {
        RefreshToken token = live("raw", "csrf");
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(RefreshToken.class))).thenAnswer(inv -> {
            // the other request won between our read and our claim
            token.setRevoked(true);
            token.setRotatedAt(Instant.now());
            token.setReplacedBy("winner");
            return null;
        });

        assertThat(service.rotate("raw", "csrf")).isPresent();
        verify(repository, never()).findByUserIdAndRevokedFalse(any());
    }

    @Test
    void blankOrUnknownTokenIsRejected() {
        assertThat(service.rotate(" ", "csrf")).isEmpty();
        assertThat(service.rotate(null, "csrf")).isEmpty();
        assertThat(service.rotate("unknown", "csrf")).isEmpty();
    }

    @Test
    void signOutNeedsTheCsrfTokenOfAKnownSession() {
        RefreshToken t = live("raw", "csrf");
        assertThatThrownBy(() -> service.revoke("raw", "wrong")).isInstanceOf(ApiException.class);
        assertThat(t.isRevoked()).isFalse();

        service.revoke("raw", "csrf");
        assertThat(t.isRevoked()).isTrue();
    }

    @Test
    void signOutWithoutOrWithAnUnknownCookieIsANoOp() {
        service.revoke(null, null);
        service.revoke("unknown", null);
        verify(repository, never()).save(any());
    }
}
