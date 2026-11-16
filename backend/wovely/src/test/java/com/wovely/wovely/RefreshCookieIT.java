package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.wovely.wovely.models.EAccountStatus;
import com.wovely.wovely.models.ERole;
import com.wovely.wovely.models.RefreshToken;
import com.wovely.wovely.models.User;
import com.wovely.wovely.repository.RoleRepository;
import com.wovely.wovely.repository.UserRepository;
import com.wovely.wovely.security.AuthCookies;
import com.wovely.wovely.services.RefreshTokenService;
import com.wovely.wovely.support.AbstractMongoIT;

/** PLAN.md 11.2 — the refresh-token cookie round trip and rotation races against real MongoDB. */
class RefreshCookieIT extends AbstractMongoIT {

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired RefreshTokenService tokens;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired PasswordEncoder encoder;

    private User user;

    @BeforeEach
    void newUser() {
        String name = "cookie" + UUID.randomUUID().toString().substring(0, 8);
        User u = new User(name, name + "@wovely.test", encoder.encode("secret123"));
        u.setRoles(java.util.Set.of(roles.findByName(ERole.ROLE_USER).orElseThrow()));
        u.setAccountStatus(EAccountStatus.ACTIVE);
        user = users.save(u);
    }

    private record Jar(String refresh, String csrf) {
        static Jar of(MvcResult r) {
            return new Jar(value(r, AuthCookies.REFRESH), value(r, AuthCookies.CSRF));
        }

        private static String value(MvcResult r, String name) {
            Cookie c = r.getResponse().getCookie(name);
            assertThat(c).as(name + " cookie").isNotNull();
            return c.getValue();
        }
    }

    private Jar signIn() throws Exception {
        return Jar.of(mvc.perform(post("/api/auth/signin").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + user.getUsername() + "\",\"password\":\"secret123\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.refreshToken").doesNotExist())
            .andReturn());
    }

    private static MockHttpServletRequestBuilder refresh(Jar jar) {
        return post("/api/auth/refresh").cookie(new Cookie(AuthCookies.REFRESH, jar.refresh()))
            .header(AuthCookies.CSRF_HEADER, jar.csrf());
    }

    private RefreshToken stored(String raw) {
        return mongo.findOne(Query.query(Criteria.where("tokenHash").is(sha256(raw))), RefreshToken.class);
    }

    private static String sha256(String raw) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void theCookieAloneRenewsTheSessionAndOnlyHashesAreStored() throws Exception {
        Jar first = signIn();
        RefreshToken row = stored(first.refresh());
        assertThat(row.getUserId()).isEqualTo(user.getId());
        assertThat(row.getCsrfHash()).isEqualTo(sha256(first.csrf()));

        Jar second = Jar.of(mvc.perform(refresh(first))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value(user.getUsername()))
            .andReturn());

        assertThat(second.refresh()).isNotEqualTo(first.refresh());
        assertThat(second.csrf()).isNotEqualTo(first.csrf());
        assertThat(stored(first.refresh()).isRevoked()).isTrue();
        assertThat(stored(first.refresh()).getReplacedBy()).isEqualTo(sha256(second.refresh()));
    }

    @Test
    void aForgedRefreshWithoutTheCsrfHeaderIsRefusedAndTheSessionSurvives() throws Exception {
        Jar jar = signIn();
        mvc.perform(post("/api/auth/refresh").cookie(new Cookie(AuthCookies.REFRESH, jar.refresh())))
            .andExpect(status().isForbidden());
        mvc.perform(refresh(new Jar(jar.refresh(), "guessed"))).andExpect(status().isForbidden());

        assertThat(stored(jar.refresh()).isRevoked()).isFalse();
        mvc.perform(refresh(jar)).andExpect(status().isOk());
    }

    @Test
    void concurrentRefreshesOfOneCookieAllSucceedAndSpendTheTokenOnce() throws Exception {
        Jar jar = signIn();
        int tabs = 8;
        ExecutorService pool = Executors.newFixedThreadPool(tabs);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Optional<RefreshTokenService.Rotation>>> results = new ArrayList<>();
        for (int i = 0; i < tabs; i++) {
            Callable<Optional<RefreshTokenService.Rotation>> call = () -> {
                start.await();
                return tokens.rotate(jar.refresh(), jar.csrf());
            };
            results.add(pool.submit(call));
        }
        start.countDown();
        List<String> issued = new ArrayList<>();
        for (var f : results) {
            issued.add(f.get().orElseThrow().session().refreshToken());
        }
        pool.shutdown();

        assertThat(issued).doesNotHaveDuplicates();
        RefreshToken spent = stored(jar.refresh());
        assertThat(spent.isRevoked()).isTrue();
        assertThat(issued).extracting(RefreshCookieIT::sha256).contains(spent.getReplacedBy());
        // nobody was mistaken for a thief: every issued session still works
        assertThat(issued).allSatisfy(raw -> assertThat(stored(raw).isRevoked()).isFalse());
    }

    @Test
    void reusingASpentCookieAfterTheGraceWindowRevokesEverySession() throws Exception {
        Jar stolen = signIn();
        Jar current = Jar.of(mvc.perform(refresh(stolen)).andExpect(status().isOk()).andReturn());
        Jar otherDevice = signIn();
        mongo.updateFirst(Query.query(Criteria.where("tokenHash").is(sha256(stolen.refresh()))),
            new Update().set("rotatedAt", Instant.now().minusSeconds(60)), RefreshToken.class);

        MvcResult reuse = mvc.perform(refresh(stolen)).andExpect(status().isUnauthorized()).andReturn();

        assertThat(reuse.getResponse().getCookie(AuthCookies.REFRESH).getMaxAge()).isZero();
        mvc.perform(refresh(current)).andExpect(status().isUnauthorized());
        mvc.perform(refresh(otherDevice)).andExpect(status().isUnauthorized());
    }

    @Test
    void signOutKillsTheCookieSessionIncludingTheGraceWindow() throws Exception {
        Jar first = signIn();
        Jar second = Jar.of(mvc.perform(refresh(first)).andExpect(status().isOk()).andReturn());

        MvcResult out = mvc.perform(post("/api/auth/signout").cookie(new Cookie(AuthCookies.REFRESH, second.refresh()))
                .header(AuthCookies.CSRF_HEADER, second.csrf()))
            .andExpect(status().isOk())
            .andReturn();

        assertThat(out.getResponse().getCookie(AuthCookies.CSRF).getMaxAge()).isZero();
        mvc.perform(refresh(second)).andExpect(status().isUnauthorized());
        // the token it replaced a moment ago can't resurrect the session either
        mvc.perform(refresh(first)).andExpect(status().isUnauthorized());
    }
}
