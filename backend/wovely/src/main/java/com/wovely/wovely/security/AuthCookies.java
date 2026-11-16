package com.wovely.wovely.security;

import java.time.Duration;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import com.wovely.wovely.services.RefreshTokenService;

/**
 * Writes the session cookies (PLAN.md 11.2).
 *
 * <ul>
 * <li>{@value #REFRESH} — the refresh token: {@code HttpOnly; Secure; SameSite=Strict; Path=/api/auth}, so scripts
 * cannot read it and the browser only sends it to the auth endpoints.</li>
 * <li>{@value #CSRF} — the CSRF token bound to it: readable by the SPA ({@code Path=/}), which echoes it in
 * {@value #CSRF_HEADER} on refresh and sign-out (double submit). Its presence also tells the SPA that a session may
 * exist, so anonymous visitors don't call refresh on every page load.</li>
 * </ul>
 * Both live as long as the refresh token. {@code AUTH_COOKIE_SECURE=false} drops {@code Secure} for plain-HTTP hosts
 * other than localhost (browsers already accept Secure cookies on http://localhost).
 */
@Component
public class AuthCookies {

    public static final String REFRESH = "wovely_refresh";
    public static final String CSRF = "XSRF-TOKEN";
    public static final String CSRF_HEADER = "X-XSRF-TOKEN";
    static final String REFRESH_PATH = "/api/auth";

    private final boolean secure;

    public AuthCookies(@Value("${wovely.app.authCookieSecure:true}") boolean secure) {
        this.secure = secure;
    }

    public void write(HttpServletResponse response, RefreshTokenService.Session session, Duration maxAge) {
        add(response, REFRESH, session.refreshToken(), REFRESH_PATH, true, maxAge);
        add(response, CSRF, session.csrfToken(), "/", false, maxAge);
    }

    public void clear(HttpServletResponse response) {
        add(response, REFRESH, "", REFRESH_PATH, true, Duration.ZERO);
        add(response, CSRF, "", "/", false, Duration.ZERO);
    }

    private void add(HttpServletResponse response, String name, String value, String path, boolean httpOnly,
            Duration maxAge) {
        ResponseCookie cookie = ResponseCookie.from(name, value)
                .httpOnly(httpOnly)
                .secure(secure)
                .sameSite("Strict")
                .path(path)
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
