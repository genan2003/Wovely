package com.wovely.wovely.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import com.wovely.wovely.models.User;
import com.wovely.wovely.security.services.UserDetailsImpl;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;

/** PLAN.md 10.4 — which requests are covered, and what happens to the key when something goes wrong. */
@ExtendWith(MockitoExtension.class)
class IdempotencyFilterTest {

    private static final String KEY = "0b0f7a52-2f0e-4c1c-9d8e-1f2a3b4c5d6e";

    @Mock IdempotencyStore store;
    IdempotencyFilter filter;
    int handled;

    @BeforeEach
    void signIn() {
        filter = new IdempotencyFilter(store);
        User user = new User("testuser", "testuser@wovely.test", "x");
        user.setId("buyer-1");
        UserDetailsImpl me = UserDetailsImpl.build(user);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(me, null, List.of()));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest request(String method, String path, String key) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, path);
        r.setContent("{\"amount\":10}".getBytes(StandardCharsets.UTF_8));
        if (key != null) {
            r.addHeader("Idempotency-Key", key);
        }
        return r;
    }

    private FilterChain answering(int status) {
        return (req, res) -> {
            handled++;
            assertThat(req.getInputStream().readAllBytes()).as("the handler still gets the body")
                    .isEqualTo("{\"amount\":10}".getBytes(StandardCharsets.UTF_8));
            ((HttpServletResponse) res).setStatus(status);
            res.setContentType("application/json");
            res.getWriter().write("{\"ok\":true}");
        };
    }

    private MockHttpServletResponse run(MockHttpServletRequest request, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private void keyIsNew() {
        when(store.claim(eq("buyer-1"), eq(KEY), any())).thenReturn(Optional.empty());
    }

    @Test
    void requestsWithoutAKeyOrOnOtherEndpointsPassThrough() throws Exception {
        assertThat(run(request("POST", "/api/orders", null), answering(201)).getStatus()).isEqualTo(201);
        assertThat(run(request("GET", "/api/orders", KEY), answering(200)).getStatus()).isEqualTo(200);
        assertThat(run(request("POST", "/api/orders/1/cancel", KEY), answering(200)).getStatus()).isEqualTo(200);
        assertThat(handled).isEqualTo(3);
        verifyNoInteractions(store);
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "short", "has spaces in it", "colon:separated", "ghimbir-țesut" })
    void anUnusableKeyIs400(String key) throws Exception {
        MockHttpServletResponse res = run(request("POST", "/api/orders", key), answering(201));
        assertThat(res.getStatus()).isEqualTo(400);
        assertThat(res.getContentAsString()).contains("Idempotency-Key");
        assertThat(handled).isZero();
        verifyNoInteractions(store);
    }

    @Test
    void anOverlongKeyIs400() throws Exception {
        assertThat(run(request("POST", "/api/orders", "a".repeat(129)), answering(201)).getStatus()).isEqualTo(400);
        assertThat(handled).isZero();
    }

    @Test
    void aBodyTooLargeToBufferIs413() throws Exception {
        MockHttpServletRequest big = request("POST", "/api/orders", KEY);
        big.setContent(new byte[IdempotencyFilter.MAX_BODY_BYTES + 1]);
        assertThat(run(big, answering(201)).getStatus()).isEqualTo(413);
        assertThat(handled).isZero();
        verifyNoInteractions(store);
    }

    @Test
    void whenRedisIsDownNothingRuns() throws Exception {
        when(store.claim(any(), any(), any())).thenThrow(new QueryTimeoutException("redis"));
        MockHttpServletResponse res = run(request("POST", "/api/orders", KEY), answering(201));
        assertThat(res.getStatus()).isEqualTo(503);
        assertThat(res.getHeader("Retry-After")).isNotNull();
        assertThat(handled).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = { 400, 403, 404, 409, 502, 503 })
    void aRejectionFreesTheKey(int status) throws Exception {
        keyIsNew();
        assertThat(run(request("POST", "/api/orders", KEY), answering(status)).getStatus()).isEqualTo(status);
        verify(store).release("buyer-1", KEY);
        verify(store, never()).complete(any(), any(), any(), anyInt(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(ints = { 200, 201, 500 })
    void aSuccessOrAnUnexpectedErrorIsKept(int status) throws Exception {
        keyIsNew();
        MockHttpServletResponse res = run(request("POST", "/api/orders", KEY), answering(status));
        assertThat(res.getContentAsString()).isEqualTo("{\"ok\":true}");
        verify(store).complete(eq("buyer-1"), eq(KEY), any(), eq(status), eq("application/json"), eq("{\"ok\":true}"));
        verify(store, never()).release(any(), any());
    }

    /** PLAN.md 8.4: the order will be placed, only not yet. A repeat has to wait, not place a second one. */
    @Test
    void anOutcomeThatIsStillOpenKeepsTheKeyClaimed() throws Exception {
        keyIsNew();
        assertThat(run(request("POST", "/api/orders", KEY), answering(504)).getStatus()).isEqualTo(504);
        verify(store, never()).release(any(), any());
        verify(store, never()).complete(any(), any(), any(), anyInt(), any(), any());
    }

    @Test
    void anExceptionKeepsTheKeyClaimed() {
        keyIsNew();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> run(request("POST", "/api/orders", KEY),
                (req, res) -> { throw new ServletException("boom"); })).isInstanceOf(ServletException.class);
        verify(store, never()).release(any(), any());
    }

    @Test
    void theCallerStillGetsTheAnswerWhenItCannotBeStored() throws Exception {
        keyIsNew();
        doThrow(new QueryTimeoutException("redis")).when(store).complete(any(), any(), any(), anyInt(), any(), any());
        MockHttpServletResponse res = run(request("POST", "/api/orders", KEY), answering(201));
        assertThat(res.getStatus()).isEqualTo(201);
        assertThat(res.getContentAsString()).isEqualTo("{\"ok\":true}");
        verify(store, never()).release(any(), any());
    }
}
