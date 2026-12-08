package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.wovely.wovely.clients.AccountMailClient;
import com.wovely.wovely.clients.AccountMailClient.Kind;
import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;
import com.wovely.wovely.repository.EmailTokenRepository;
import com.wovely.wovely.repository.UserRepository;
import com.wovely.wovely.security.AuthCookies;
import com.wovely.wovely.support.AbstractMongoIT;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PLAN.md 9.1 end to end on real MongoDB: signup → unverified (checkout 403) → link → verified token; reset revokes
 * every session; links work once; change of email switches only after its link. The mail client is the boundary.
 */
class EmailVerificationIT extends AbstractMongoIT {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired EmailTokenRepository tokens;
    @MockitoBean AccountMailClient mail;

    static final JsonMapper JSON = JsonMapper.builder().build();

    private String newUser() throws Exception {
        String name = "u" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + name + "\",\"email\":\"" + name + "@wovely.test\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk());
        return name;
    }

    private String mailed(String to, Kind kind) {
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5_000)).send(anyString(), eq(to), eq(kind), token.capture());
        return token.getValue();
    }

    private MvcResult signIn(String name, String password) throws Exception {
        return mvc.perform(post("/api/auth/signin").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + name + "\",\"password\":\"" + password + "\"}")).andReturn();
    }

    private static JsonNode body(MvcResult r) throws Exception {
        return JSON.readTree(r.getResponse().getContentAsString());
    }

    private static JsonNode claims(String jwt) {
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private static String verifyBody(String token) {
        return "{\"token\":\"" + token + "\"}";
    }

    @Test
    void aNewAccountIsUnverifiedUntilItsLinkIsUsedOnce() throws Exception {
        String name = newUser();
        String link = mailed(name + "@wovely.test", Kind.VERIFY_EMAIL);
        assertThat(tokens.findAll()).noneMatch(t -> link.equals(t.getTokenHash())); // only the hash is stored

        JsonNode before = body(signIn(name, "secret123"));
        assertThat(before.path("emailVerified").asBoolean()).isFalse();
        assertThat(claims(before.path("accessToken").asString()).path("ev").asBoolean()).isFalse();
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + before.path("accessToken").asString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"productId\":\"p-1\",\"quantity\":1}],\"deliveryOption\":\"BICYCLE\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message").value("Confirm your email address before checking out"));

        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content(verifyBody(link)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.emailVerified").value(true));
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content(verifyBody(link)))
            .andExpect(status().isBadRequest());

        JsonNode after = body(signIn(name, "secret123"));
        assertThat(after.path("emailVerified").asBoolean()).isTrue();
        assertThat(claims(after.path("accessToken").asString()).path("ev").asBoolean()).isTrue();
    }

    @Test
    void anExpiredLinkIsRefused() throws Exception {
        String name = newUser();
        String link = mailed(name + "@wovely.test", Kind.VERIFY_EMAIL);
        EmailToken stored = tokens.findAll().stream()
                .filter(t -> t.getEmail().equals(name + "@wovely.test")).findFirst().orElseThrow();
        stored.setExpiresAt(Instant.now().minusSeconds(1));
        tokens.save(stored);

        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content(verifyBody(link)))
            .andExpect(status().isBadRequest());
        assertThat(users.findByUsername(name).orElseThrow().isEmailVerified()).isFalse();
    }

    @Test
    void aResetSetsTheNewPasswordAndEndsEverySession() throws Exception {
        String name = newUser();
        MvcResult session = signIn(name, "secret123");
        Cookie refresh = session.getResponse().getCookie(AuthCookies.REFRESH);
        Cookie csrf = session.getResponse().getCookie(AuthCookies.CSRF);

        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + name + "@wovely.test\"}"))
            .andExpect(status().isAccepted());
        String link = mailed(name + "@wovely.test", Kind.RESET_PASSWORD);

        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + link + "\",\"password\":\"brand-new-1\"}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + link + "\",\"password\":\"another-2\"}"))
            .andExpect(status().isBadRequest()); // single use

        assertThat(signIn(name, "secret123").getResponse().getStatus()).isEqualTo(401);
        assertThat(signIn(name, "brand-new-1").getResponse().getStatus()).isEqualTo(200);
        mvc.perform(post("/api/auth/refresh").cookie(refresh).header(AuthCookies.CSRF_HEADER, csrf.getValue()))
            .andExpect(status().isUnauthorized()); // the old session is gone
        assertThat(users.findByUsername(name).orElseThrow().isEmailVerified()).as("the reset proved the inbox").isTrue();
    }

    @Test
    void anUnknownAddressGetsTheSameAnswerAndNoEmail() throws Exception {
        String known = newUser();
        String a = mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + known + "@wovely.test\"}")).andReturn().getResponse().getContentAsString();
        String b = mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"nobody-" + known + "@wovely.test\"}")).andReturn().getResponse().getContentAsString();

        assertThat(a).isEqualTo(b);
        verify(mail, after(500).never()).send(anyString(), eq("nobody-" + known + "@wovely.test"), eq(Kind.RESET_PASSWORD),
                anyString());
    }

    @Test
    void aNewAddressReplacesTheOldOneOnlyWhenItsLinkIsUsed() throws Exception {
        String name = newUser();
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content(verifyBody(mailed(name + "@wovely.test", Kind.VERIFY_EMAIL)))).andExpect(status().isOk());
        String access = body(signIn(name, "secret123")).path("accessToken").asString();

        mvc.perform(post("/api/user/me/email").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"newEmail\":\"new-" + name + "@wovely.test\",\"currentPassword\":\"secret123\"}"))
            .andExpect(status().isAccepted());
        assertThat(users.findByUsername(name).orElseThrow().getEmail()).isEqualTo(name + "@wovely.test");

        String link = mailed("new-" + name + "@wovely.test", Kind.CHANGE_EMAIL);
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content(verifyBody(link)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.email").value("new-" + name + "@wovely.test"));
        var user = users.findByUsername(name).orElseThrow();
        assertThat(user.getEmail()).isEqualTo("new-" + name + "@wovely.test");
        assertThat(user.getPendingEmail()).isNull();
        assertThat(tokens.findAll()).filteredOn(t -> t.getPurpose() == EEmailTokenPurpose.VERIFY_EMAIL
                && t.getUserId().equals(user.getId()) && t.getUsedAt() == null).isEmpty();
    }
}
