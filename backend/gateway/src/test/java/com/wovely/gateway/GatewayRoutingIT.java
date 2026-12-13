package com.wovely.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.Key;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/** PLAN.md 4.1 — routing, edge security, correlation ids and rate limiting against real Redis. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing
class GatewayRoutingIT {

    static final String SECRET = "dGVzdC1zZWNyZXQtdGVzdC1zZWNyZXQtdGVzdC1zZWNyZXQtdGVzdC1zZWNyZXQ=";

    static final MockWebServer CORE = start();
    static final MockWebServer PRODUCTS = start();
    static final MockWebServer INVENTORY = start();
    static final MockWebServer SEARCH = start();
    static final MockWebServer NOTIFICATIONS = start();
    static final MockWebServer PAYMENTS = start();
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.1-alpine").withExposedPorts(6379);

    static {
        REDIS.start();
    }

    private static MockWebServer start() {
        MockWebServer s = new MockWebServer();
        try {
            s.start();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return s;
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("CORE_URL", () -> CORE.url("/").toString());
        r.add("PRODUCTS_URL", () -> PRODUCTS.url("/").toString());
        r.add("INVENTORY_URL", () -> INVENTORY.url("/").toString());
        r.add("SEARCH_URL", () -> SEARCH.url("/").toString());
        r.add("NOTIFICATIONS_URL", () -> NOTIFICATIONS.url("/").toString());
        r.add("PAYMENTS_URL", () -> PAYMENTS.url("/").toString());
        r.add("SEARCH_TIMEOUT", () -> "1s");
        r.add("JWT_SECRET", () -> SECRET);
        r.add("REDIS_HOST", REDIS::getHost);
        r.add("REDIS_PORT", () -> REDIS.getMappedPort(6379));
        r.add("AUTH_RATE_PER_SEC", () -> 1);
        r.add("AUTH_BURST", () -> 3);
    }

    @AfterAll
    static void stop() throws Exception {
        CORE.shutdown();
        PRODUCTS.shutdown();
        INVENTORY.shutdown();
        SEARCH.shutdown();
        NOTIFICATIONS.shutdown();
        PAYMENTS.shutdown();
        REDIS.stop();
    }

    @Autowired WebTestClient client;

    @BeforeEach
    void drain() throws Exception {
        for (MockWebServer s : List.of(CORE, PRODUCTS, INVENTORY, SEARCH, NOTIFICATIONS, PAYMENTS)) {
            while (s.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
                // discard requests left over from earlier tests
            }
        }
    }

    static String token(String uid, long ttlMs) {
        Key key = Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET));
        return Jwts.builder().setSubject("testuser").claim("uid", uid).claim("roles", List.of("ROLE_USER"))
                .setIssuedAt(new Date()).setExpiration(new Date(System.currentTimeMillis() + ttlMs)).signWith(key).compact();
    }

    private static RecordedRequest next(MockWebServer s) throws InterruptedException {
        return s.takeRequest(2, TimeUnit.SECONDS);
    }

    @Test
    void routesByPathPrefix() throws Exception {
        PRODUCTS.enqueue(new MockResponse().setBody("[]").addHeader("Content-Type", "application/json"));
        client.get().uri("/api/products?deliveryEmission=ZERO").exchange().expectStatus().isOk();
        assertThat(next(PRODUCTS).getPath()).isEqualTo("/api/products?deliveryEmission=ZERO");

        PRODUCTS.enqueue(new MockResponse().setBody("{}"));
        client.get().uri("/api/reviews/product/p-1").exchange().expectStatus().isOk();
        assertThat(next(PRODUCTS).getPath()).isEqualTo("/api/reviews/product/p-1");

        INVENTORY.enqueue(new MockResponse().setBody("[]"));
        client.get().uri("/api/inventory/seller/s-1").exchange().expectStatus().isOk();
        assertThat(next(INVENTORY).getPath()).isEqualTo("/api/inventory/seller/s-1");

        for (String path : List.of("/api/wallet", "/api/wallet/transactions?limit=5", "/api/admin/payments/trial-balance")) {
            PAYMENTS.enqueue(new MockResponse().setBody("{}"));
            client.get().uri(path).exchange().expectStatus().isOk();
            assertThat(next(PAYMENTS).getPath()).isEqualTo(path);
        }

        CORE.enqueue(new MockResponse().setBody("[]"));
        client.get().uri("/api/orders/buyer/b-1").exchange().expectStatus().isOk();
        assertThat(next(CORE).getPath()).isEqualTo("/api/orders/buyer/b-1");
    }

    @Test
    void internalEndpointsAreNotReachableFromOutside() throws Exception {
        client.post().uri("/internal/products/seller/s/product/p/reduce-stock")
            .header(EdgeFilter.INTERNAL_KEY_HEADER, "guess")
            .exchange().expectStatus().isNotFound()
            .expectBody().jsonPath("$.status").isEqualTo(404);
        assertThat(next(PRODUCTS)).isNull();
        assertThat(next(CORE)).isNull();
    }

    @Test
    void clientSentInternalKeyIsStripped() throws Exception {
        CORE.enqueue(new MockResponse().setBody("{}"));
        client.get().uri("/api/user/me").header(EdgeFilter.INTERNAL_KEY_HEADER, "stolen").exchange().expectStatus().isOk();
        assertThat(next(CORE).getHeader(EdgeFilter.INTERNAL_KEY_HEADER)).isNull();
    }

    /** PLAN.md 10.4: the key reaches core, and the SPA can read whether an answer is a replay or worth retrying. */
    @Test
    void idempotencyHeadersPassBothWays() throws Exception {
        CORE.enqueue(new MockResponse().setResponseCode(409).setBody("{}")
                .addHeader("Retry-After", "2").addHeader("Idempotency-Replayed", "true"));
        client.post().uri("/api/orders").header("Origin", "http://localhost:4200")
            .header("Idempotency-Key", "key-0123456789abcdef").exchange()
            .expectStatus().isEqualTo(409)
            .expectHeader().valueEquals("Retry-After", "2")
            .expectHeader().valueEquals("Idempotency-Replayed", "true")
            .expectHeader().value("Access-Control-Expose-Headers", exposed -> assertThat(exposed)
                    .contains("Retry-After", "Idempotency-Replayed"));
        assertThat(next(CORE).getHeader("Idempotency-Key")).isEqualTo("key-0123456789abcdef");

        client.options().uri("/api/orders").header("Origin", "http://localhost:4200")
            .header("Access-Control-Request-Method", "POST")
            .header("Access-Control-Request-Headers", "Idempotency-Key").exchange()
            .expectStatus().isOk()
            .expectHeader().valueEquals("Access-Control-Allow-Headers", "Idempotency-Key");
    }

    @Test
    void invalidOrExpiredTokensStopAtTheEdge() throws Exception {
        for (String bad : new String[] { "garbage", token("u-1", -1000) }) {
            client.get().uri("/api/user/me").header("Authorization", "Bearer " + bad).exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.message").isEqualTo("Invalid or expired token");
        }
        assertThat(next(CORE)).isNull();

        CORE.enqueue(new MockResponse().setBody("{}"));
        String good = token("u-1", 60_000);
        client.get().uri("/api/user/me").header("Authorization", "Bearer " + good).exchange().expectStatus().isOk();
        assertThat(next(CORE).getHeader("Authorization")).isEqualTo("Bearer " + good);
    }

    @Test
    void correlationIdIsCreatedOrReusedAndForwarded() throws Exception {
        CORE.enqueue(new MockResponse().setBody("{}"));
        String created = client.get().uri("/api/user/me").exchange().expectStatus().isOk()
            .returnResult(String.class).getResponseHeaders().getFirst(EdgeFilter.CORRELATION_HEADER);
        assertThat(created).matches("[0-9a-f-]{36}");
        assertThat(next(CORE).getHeader(EdgeFilter.CORRELATION_HEADER)).isEqualTo(created);

        CORE.enqueue(new MockResponse().setBody("{}"));
        client.get().uri("/api/user/me").header(EdgeFilter.CORRELATION_HEADER, "client-abc-123").exchange()
            .expectHeader().valueEquals(EdgeFilter.CORRELATION_HEADER, "client-abc-123");
        assertThat(next(CORE).getHeader(EdgeFilter.CORRELATION_HEADER)).isEqualTo("client-abc-123");

        CORE.enqueue(new MockResponse().setBody("{}"));
        String replaced = client.get().uri("/api/user/me").header(EdgeFilter.CORRELATION_HEADER, "bad id; drop <script>").exchange()
            .returnResult(String.class).getResponseHeaders().getFirst(EdgeFilter.CORRELATION_HEADER);
        assertThat(replaced).matches("[0-9a-f-]{36}");
        next(CORE);
    }

    @Test
    void signInIsRateLimitedPerClient() throws Exception {
        int ok = 0, limited = 0;
        for (int i = 0; i < 8; i++) {
            CORE.enqueue(new MockResponse().setBody("{}"));
            int status = client.post().uri("/api/auth/signin").header("X-Real-IP", "203.0.113.7")
                .bodyValue("{}").exchange().returnResult(String.class).getStatus().value();
            if (status == 200) ok++;
            if (status == 429) limited++;
        }
        assertThat(ok).isBetween(3, 4);  // burst 3 (+1 if a token refilled meanwhile)
        assertThat(limited).isGreaterThanOrEqualTo(4);

        CORE.enqueue(new MockResponse().setBody("{}"));
        client.post().uri("/api/auth/signin").header("X-Real-IP", "198.51.100.9").bodyValue("{}")
            .exchange().expectStatus().isOk(); // a different client has its own bucket
    }

    @Test
    void theGatewayStartsOrContinuesTheTraceAndHandsItToTheService() throws Exception {
        // PLAN.md 10.1: W3C trace context, so gateway → service → … is one trace in Tempo
        PRODUCTS.enqueue(new MockResponse().setBody("[]").addHeader("Content-Type", "application/json"));
        client.get().uri("/api/products").exchange().expectStatus().isOk();
        String started = next(PRODUCTS).getHeader("traceparent");
        assertThat(started).as("a new trace starts at the edge").matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]");

        String incoming = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        PRODUCTS.enqueue(new MockResponse().setBody("[]").addHeader("Content-Type", "application/json"));
        client.get().uri("/api/products").header("traceparent", incoming).exchange().expectStatus().isOk();
        String forwarded = next(PRODUCTS).getHeader("traceparent");
        assertThat(forwarded).as("the caller's trace continues").startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-");
        assertThat(forwarded).as("as a child span of the gateway").doesNotContain("00f067aa0ba902b7");
    }

    @Test
    void accountEmailRoutesAllowOneRequestPerClientAtATime() throws Exception {
        int ok = 0, limited = 0;
        CORE.enqueue(new MockResponse().setResponseCode(202).setBody("{}")); // only the first request reaches core
        for (int i = 0; i < 3; i++) {
            int status = client.post().uri("/api/auth/forgot-password").header("X-Real-IP", "203.0.113.50")
                .bodyValue("{}").exchange().returnResult(String.class).getStatus().value();
            if (status == 202) ok++;
            if (status == 429) limited++;
        }
        assertThat(ok).isEqualTo(1); // PLAN.md 9.1: one email per client per 10 s
        assertThat(limited).isEqualTo(2);
        assertThat(next(CORE).getPath()).isEqualTo("/api/auth/forgot-password");

        String auth = "Bearer " + token("buyer-77", 60_000);
        CORE.enqueue(new MockResponse().setResponseCode(202).setBody("{}"));
        client.post().uri("/api/user/me/verification-email").header("Authorization", auth).exchange()
            .expectStatus().isAccepted();
        assertThat(next(CORE).getPath()).isEqualTo("/api/user/me/verification-email");
        client.post().uri("/api/user/me/email").header("Authorization", auth).bodyValue("{}").exchange()
            .expectStatus().isEqualTo(429); // the same signed-in user's bucket

        CORE.enqueue(new MockResponse().setBody("{}"));
        client.post().uri("/api/auth/signin").header("X-Real-IP", "203.0.113.50").bodyValue("{}")
            .exchange().expectStatus().isOk(); // sign-in keeps its own bucket
        drainCore();
    }

    private static void drainCore() throws InterruptedException {
        while (CORE.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // requests of this test
        }
    }

    @Test
    void notificationsRouteToTheNotificationServiceAndTheStreamFlows() throws Exception {
        String auth = "Bearer " + token("buyer-1", 60_000);
        NOTIFICATIONS.enqueue(new MockResponse().setBody("{\"count\":2}").addHeader("Content-Type", "application/json"));
        client.get().uri("/api/notifications/unread-count").header("Authorization", auth).exchange()
            .expectStatus().isOk().expectBody().jsonPath("$.count").isEqualTo(2);
        assertThat(next(NOTIFICATIONS).getPath()).isEqualTo("/api/notifications/unread-count");

        NOTIFICATIONS.enqueue(new MockResponse().addHeader("Content-Type", "text/event-stream")
                .setBody("event:unread\ndata:{\"count\":2}\n\n"));
        String stream = client.get().uri("/api/notifications/stream").header("Authorization", auth)
            .accept(org.springframework.http.MediaType.TEXT_EVENT_STREAM).exchange()
            .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
        assertThat(stream).contains("event:unread");
        assertThat(next(NOTIFICATIONS).getPath()).isEqualTo("/api/notifications/stream");
        assertThat(next(CORE)).isNull();
    }

    @Test
    void searchRoutesToTheSearchService() throws Exception {
        SEARCH.enqueue(new MockResponse().setBody("{\"total\":0}").addHeader("Content-Type", "application/json"));
        client.get().uri("/api/search?q=pulover&material=wool").exchange().expectStatus().isOk()
            .expectBody().jsonPath("$.total").isEqualTo(0);
        assertThat(next(SEARCH).getPath()).isEqualTo("/api/search?q=pulover&material=wool");

        SEARCH.enqueue(new MockResponse().setBody("[]"));
        client.get().uri("/api/search/suggest?q=pu").exchange().expectStatus().isOk();
        assertThat(next(SEARCH).getPath()).isEqualTo("/api/search/suggest?q=pu");

        SEARCH.enqueue(new MockResponse().setResponseCode(202).setBody("{}"));
        client.post().uri("/api/admin/search/reindex").header("Authorization", "Bearer " + token("admin-1", 60_000))
            .exchange().expectStatus().isAccepted();
        assertThat(next(SEARCH).getPath()).isEqualTo("/api/admin/search/reindex");
        assertThat(next(CORE)).isNull();
    }

    @Test
    void searchDownOrSlowFallsBackToProductsFast() throws Exception {
        SEARCH.enqueue(new MockResponse().setResponseCode(503).setBody("{}"));
        client.get().uri("/api/search?q=x").exchange()
            .expectStatus().isEqualTo(503)
            .expectHeader().valueEquals(SearchFallback.HEADER, "products")
            .expectBody().jsonPath("$.message").isEqualTo("Search is temporarily unavailable");
        next(SEARCH);

        SEARCH.enqueue(new MockResponse().setBody("{}").setHeadersDelay(5, TimeUnit.SECONDS));
        long started = System.currentTimeMillis();
        client.get().uri("/api/search?q=slow").exchange()
            .expectStatus().isEqualTo(503)
            .expectHeader().valueEquals(SearchFallback.HEADER, "products");
        assertThat(System.currentTimeMillis() - started).as("time limit, not the upstream delay").isLessThan(4_000);
        next(SEARCH);
    }

    @Test
    void photoLookupGoesToSearchWithoutTheProductsFallback() throws Exception {
        SEARCH.enqueue(new MockResponse().setBody("{\"method\":\"EMBEDDING\",\"matches\":[]}").addHeader("Content-Type", "application/json"));
        client.post().uri("/api/search/photo-lookup").header("Authorization", "Bearer " + token("seller-1", 60_000))
            .bodyValue("{\"mediaId\":\"m-1\"}").header("Content-Type", "application/json")
            .exchange().expectStatus().isOk().expectBody().jsonPath("$.method").isEqualTo("EMBEDDING");
        assertThat(next(SEARCH).getPath()).isEqualTo("/api/search/photo-lookup");

        SEARCH.enqueue(new MockResponse().setResponseCode(503).setBody("{\"message\":\"Photo search is temporarily unavailable\"}"));
        client.post().uri("/api/search/photo-lookup").header("Authorization", "Bearer " + token("seller-1", 60_000))
            .bodyValue("{\"mediaId\":\"m-1\"}").header("Content-Type", "application/json")
            .exchange().expectStatus().isEqualTo(503)
            .expectHeader().doesNotExist(SearchFallback.HEADER)
            .expectBody().jsonPath("$.message").isEqualTo("Photo search is temporarily unavailable");
        next(SEARCH);
    }
}
