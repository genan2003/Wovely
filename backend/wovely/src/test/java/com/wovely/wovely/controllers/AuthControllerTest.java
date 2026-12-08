package com.wovely.wovely.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.models.ERole;
import com.wovely.wovely.models.Role;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.RoleRepository;
import com.wovely.wovely.support.SecuredWebMvcTest;
import com.wovely.wovely.support.TestTokens;
import com.wovely.wovely.models.EAccountStatus;
import com.wovely.wovely.security.AuthCookies;
import com.wovely.wovely.services.RefreshTokenService;

/** PLAN.md 1.1 — public signup must never grant ROLE_ADMIN; 2.9 / 11.2 — refresh tokens in cookies. */
@WebMvcTest(AuthController.class)
@Import(AuthCookies.class)
class AuthControllerTest extends SecuredWebMvcTest {

    @MockitoBean
    RoleRepository roleRepository;

    @MockitoBean
    RefreshTokenService refreshTokenService;

    @MockitoBean
    com.wovely.wovely.services.AccountService accountService;

    @BeforeEach
    void roles() {
        for (ERole r : ERole.values()) {
            when(roleRepository.findByName(r)).thenReturn(Optional.of(new Role(r)));
        }
        when(userRepository.existsByUsername(any())).thenReturn(false);
        when(userRepository.existsByEmail(any())).thenReturn(false);
    }

    private static String signup(String rolesJson) {
        return "{\"username\":\"newbie\",\"email\":\"newbie@wovely.test\",\"password\":\"secret123\""
                + (rolesJson != null ? ",\"roles\":" + rolesJson : "") + "}";
    }

    @Test
    void signupWithAdminRoleIsRejected() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup("[\"admin\"]")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Error: Role 'admin' cannot be self-assigned."));
        verify(userRepository, never()).save(any());
    }

    @Test
    void signupWithAdminHiddenAmongOtherRolesIsRejected() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup("[\"seller\",\"ADMIN\"]")))
            .andExpect(status().isBadRequest());
        verify(userRepository, never()).save(any());
    }

    @Test
    void signupAsSellerGrantsSellerRole() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup("[\"seller\"]")))
            .andExpect(status().isOk());
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getRoles()).extracting(Role::getName).containsExactly(ERole.ROLE_SELLER);
    }

    @Test
    void unknownRolesAreRejectedNotSilentlyDowngraded() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup("[\"moderator\"]")))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Error: Unknown role 'moderator'. Use 'user' or 'seller'."));
        verify(userRepository, never()).save(any());
    }

    @Test
    void roleNamesAreCaseInsensitive() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup("[\"Seller\"]")))
            .andExpect(status().isOk());
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getRoles()).extracting(Role::getName).containsExactly(ERole.ROLE_SELLER);
    }

    @Test
    void signupWithoutRolesGrantsUserRole() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup(null)))
            .andExpect(status().isOk());
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getRoles()).extracting(Role::getName).containsExactly(ERole.ROLE_USER);
    }

    @Test
    void signupValidationErrorsAreBadRequest() throws Exception {
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"ab\",\"email\":\"nope\",\"password\":\"1\"}"))
            .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------- refresh tokens (PLAN.md 2.9) in cookies (PLAN.md 11.2)

    private static final RefreshTokenService.Session OLD = new RefreshTokenService.Session("old-refresh", "old-csrf");
    private static final RefreshTokenService.Session NEW = new RefreshTokenService.Session("new-refresh", "new-csrf");

    private static MockHttpServletRequestBuilder refresh() {
        return post("/api/auth/refresh").cookie(new Cookie(AuthCookies.REFRESH, OLD.refreshToken()))
            .header(AuthCookies.CSRF_HEADER, OLD.csrfToken());
    }

    private static List<String> setCookies(MvcResult result) {
        return result.getResponse().getHeaders(HttpHeaders.SET_COOKIE);
    }

    private static String setCookie(MvcResult result, String name) {
        return setCookies(result).stream().filter(c -> c.startsWith(name + "=")).findFirst()
            .orElseThrow(() -> new AssertionError("no Set-Cookie for " + name + " in " + setCookies(result)));
    }

    @Test
    void signinSetsAnHttpOnlyRefreshCookieAndAReadableCsrfCookieButNoTokenInTheBody() throws Exception {
        users.get("testuser").setPassword(new BCryptPasswordEncoder().encode("secret123"));
        when(refreshTokenService.issue(TestTokens.BUYER_ID)).thenReturn(NEW);
        when(refreshTokenService.validity()).thenReturn(Duration.ofDays(7));

        MvcResult result = mvc.perform(post("/api/auth/signin").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"testuser\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andReturn();

        assertThat(setCookie(result, AuthCookies.REFRESH))
            .startsWith("wovely_refresh=new-refresh;")
            .contains("Path=/api/auth", "Max-Age=604800", "HttpOnly", "Secure", "SameSite=Strict");
        assertThat(setCookie(result, AuthCookies.CSRF))
            .startsWith("XSRF-TOKEN=new-csrf;")
            .contains("Path=/;", "Max-Age=604800", "Secure", "SameSite=Strict")
            .doesNotContain("HttpOnly");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("new-refresh", "new-csrf");
    }

    @Test
    void refreshReadsTheCookieAndCsrfHeaderAndRotatesBothCookies() throws Exception {
        when(refreshTokenService.rotate("old-refresh", "old-csrf"))
            .thenReturn(Optional.of(new RefreshTokenService.Rotation(TestTokens.BUYER_ID, NEW)));
        when(refreshTokenService.validity()).thenReturn(Duration.ofDays(7));

        MvcResult result = mvc.perform(refresh())
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andExpect(jsonPath("$.username").value("testuser"))
            .andExpect(jsonPath("$.expiresInMs").value(3600000))
            .andReturn();

        assertThat(setCookie(result, AuthCookies.REFRESH)).startsWith("wovely_refresh=new-refresh;").contains("HttpOnly");
        assertThat(setCookie(result, AuthCookies.CSRF)).startsWith("XSRF-TOKEN=new-csrf;");
    }

    @Test
    void aRefreshTokenInTheBodyIsIgnored() throws Exception {
        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"old-refresh\"}"))
            .andExpect(status().isUnauthorized());
        verify(refreshTokenService).rotate(null, null);
    }

    @Test
    void refreshWithoutTheCsrfHeaderIsForbiddenAndKeepsTheCookies() throws Exception {
        when(refreshTokenService.rotate("old-refresh", null))
            .thenThrow(ApiException.forbidden("CSRF token missing or invalid"));

        MvcResult result = mvc.perform(post("/api/auth/refresh").cookie(new Cookie(AuthCookies.REFRESH, "old-refresh")))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message").value("CSRF token missing or invalid"))
            .andReturn();
        assertThat(setCookies(result)).isEmpty();
    }

    @Test
    void refreshWithUnknownTokenIsUnauthorizedAndClearsTheCookies() throws Exception {
        when(refreshTokenService.rotate(any(), any())).thenReturn(Optional.empty());

        MvcResult result = mvc.perform(refresh()).andExpect(status().isUnauthorized()).andReturn();

        assertThat(setCookie(result, AuthCookies.REFRESH)).startsWith("wovely_refresh=;").contains("Max-Age=0");
        assertThat(setCookie(result, AuthCookies.CSRF)).startsWith("XSRF-TOKEN=;").contains("Max-Age=0");
    }

    @Test
    void bannedUserCannotRefreshAndIsSignedOutEverywhere() throws Exception {
        users.get("testuser").setAccountStatus(EAccountStatus.BANNED);
        when(refreshTokenService.rotate("old-refresh", "old-csrf"))
            .thenReturn(Optional.of(new RefreshTokenService.Rotation(TestTokens.BUYER_ID, NEW)));

        MvcResult result = mvc.perform(refresh()).andExpect(status().isUnauthorized()).andReturn();

        verify(refreshTokenService).revokeAll(TestTokens.BUYER_ID);
        assertThat(setCookie(result, AuthCookies.REFRESH)).contains("Max-Age=0");
        users.get("testuser").setAccountStatus(EAccountStatus.ACTIVE);
    }

    @Test
    void signoutRevokesTheCookieSessionAndClearsBothCookies() throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/signout").cookie(new Cookie(AuthCookies.REFRESH, "r"))
                .header(AuthCookies.CSRF_HEADER, "c"))
            .andExpect(status().isOk())
            .andReturn();
        verify(refreshTokenService).revoke("r", "c");
        assertThat(setCookie(result, AuthCookies.REFRESH)).contains("Max-Age=0", "Path=/api/auth");
        assertThat(setCookie(result, AuthCookies.CSRF)).contains("Max-Age=0", "Path=/");
    }

    @Test
    void forgedSignoutWithoutCsrfIsForbiddenAndKeepsTheCookies() throws Exception {
        org.mockito.Mockito.doThrow(ApiException.forbidden("CSRF token missing or invalid"))
            .when(refreshTokenService).revoke("r", null);
        MvcResult result = mvc.perform(post("/api/auth/signout").cookie(new Cookie(AuthCookies.REFRESH, "r")))
            .andExpect(status().isForbidden())
            .andReturn();
        assertThat(setCookies(result)).isEmpty();
    }

    // ---------------------------------------------------------------- PLAN.md 9.1

    @Test
    void signupCreatesAnUnverifiedAccountAndSendsTheLink() throws Exception {
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(signup(null)))
            .andExpect(status().isOk());
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().isEmailVerified()).isFalse();
        verify(accountService).sendVerification(saved.getValue());
    }

    @Test
    void forgotPasswordAnswersTheSameForKnownAndUnknownAddresses() throws Exception {
        String known = mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"testuser@wovely.test\"}"))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"ghost@wovely.test\"}"))
            .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(known).isEqualTo(unknown);
        verify(accountService).forgotPassword("testuser@wovely.test");
        verify(accountService).forgotPassword("ghost@wovely.test");
    }

    @Test
    void forgotPasswordNeedsAnEmailShapedAddress() throws Exception {
        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"nope\"}"))
            .andExpect(status().isBadRequest());
        verify(accountService, never()).forgotPassword(any());
    }

    @Test
    void resetPasswordValidatesThePasswordAndPassesTheToken() throws Exception {
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"tok\",\"password\":\"123\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"tok\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk());
        verify(accountService).resetPassword("tok", "secret123");
    }

    @Test
    void anExpiredResetLinkIs400() throws Exception {
        doThrow(ApiException.badRequest("This link is invalid or has expired")).when(accountService)
            .resetPassword("old", "secret123");
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"old\",\"password\":\"secret123\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("This link is invalid or has expired"));
    }

    @Test
    void verifyingAnEmailNeedsNoSessionAndSaysSo() throws Exception {
        User u = new User("ana", "ana@wovely.test", "x");
        u.setEmailVerified(true);
        when(accountService.verifyEmail("tok")).thenReturn(u);
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"tok\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.emailVerified").value(true))
            .andExpect(jsonPath("$.email").value("ana@wovely.test"));
    }
}
