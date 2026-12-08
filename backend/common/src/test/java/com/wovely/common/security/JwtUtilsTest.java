package com.wovely.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;

/** PLAN.md 9.1 — services learn from the token whether the caller's email address is verified. */
class JwtUtilsTest {

    static final String SECRET = "ujNbPAGunYr5/ls4M6TLvPAQYzXttge7ACMk1KYrPn+HvoDk+l6QN/EIzPHNSzUYvrdgcDpYk/3t5tQmuoMKdQ==";
    final JwtUtils jwt = new JwtUtils(SECRET);

    static JwtBuilder token() {
        return Jwts.builder().setSubject("ana").claim("uid", "u-1").claim("roles", List.of("ROLE_USER"))
                .setIssuedAt(new Date()).setExpiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET)), SignatureAlgorithm.HS256);
    }

    @Test
    void readsAnUnverifiedEmail() {
        JwtPrincipal p = jwt.parse(token().claim("ev", false).compact()).orElseThrow();
        assertThat(p.emailVerified()).isFalse();
        assertThat(p.userId()).isEqualTo("u-1");
    }

    @Test
    void readsAVerifiedEmail() {
        assertThat(jwt.parse(token().claim("ev", true).compact()).orElseThrow().emailVerified()).isTrue();
    }

    @Test
    void tokensFromBeforeTheClaimCountAsVerified() {
        assertThat(jwt.parse(token().compact()).orElseThrow().emailVerified()).isTrue();
    }

    @Test
    void servicesAndOldCallersAreVerified() {
        assertThat(JwtPrincipal.service().emailVerified()).isTrue();
        assertThat(new JwtPrincipal("u", "u", List.of()).emailVerified()).isTrue();
    }
}
