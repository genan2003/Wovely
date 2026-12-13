package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.checkout.CheckoutRecoveryJob;
import com.wovely.wovely.clients.CatalogClient;
import com.wovely.wovely.clients.CatalogClient.ProductSnapshot;
import com.wovely.wovely.clients.InventoryClient;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.repository.ReturnRequestRepository;
import com.wovely.wovely.repository.UserRepository;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;
import com.wovely.wovely.support.Orders;
import com.wovely.wovely.support.TestTokens;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PLAN.md 10.4 on real MongoDB and Redis: a retried request with the same Idempotency-Key takes effect once. */
class IdempotencyIT extends AbstractMongoIT {

    /** Same version as docker-compose. */
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4.1-alpine").withExposedPorts(6379);

    static {
        REDIS.start();
    }

    @Autowired MockMvc mvc;
    @MockitoSpyBean OrderRepository orders;
    @Autowired ReturnRequestRepository returns;
    @Autowired UserRepository users;
    @Autowired FakePayments payments;
    @Autowired CheckoutRecoveryJob recovery;
    @Autowired MongoTemplate mongo;
    @Autowired StringRedisTemplate redis;
    @MockitoBean CatalogClient catalog;
    @MockitoBean InventoryClient inventory;

    private String id(String username) {
        return users.findByUsername(username).orElseThrow().getId(); // dev seed, matches TestTokens
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private MockHttpServletResponse send(String path, String token, String key, String body) throws Exception {
        MockHttpServletRequestBuilder req = post(path).header("Authorization", TestTokens.bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            req.header("Idempotency-Key", key);
        }
        return mvc.perform(req).andReturn().getResponse();
    }

    /** A 10.00 RON product of the seeded seller; its random id identifies the orders of one test. */
    private String product() {
        String id = "p-" + UUID.randomUUID();
        when(catalog.getProduct(id)).thenReturn(
                new ProductSnapshot(id, "Basket", 1000L, id("seller"), "img", "APPROVED", 10));
        return id;
    }

    private static String checkoutBody(String productId) {
        return "{\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":1}],"
                + "\"shippingAddress\":\"Str. Lipscani 1, Bucharest\",\"deliveryOption\":\"BICYCLE\"}";
    }

    private long ordersFor(String productId) {
        return mongo.count(new Query(Criteria.where("items.productId").is(productId)), Order.class);
    }

    @Test
    void aRetriedCheckoutPlacesOneOrderAndGetsTheSameResponse() throws Exception {
        payments.give(id("testuser"), 50_000);
        long before = payments.balance(id("testuser"));
        String product = product();
        String key = newKey();

        MockHttpServletResponse first = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
        long afterFirst = payments.balance(id("testuser"));
        MockHttpServletResponse retry = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));

        assertThat(first.getStatus()).isEqualTo(201);
        assertThat(first.getHeader("Idempotency-Replayed")).isNull();
        assertThat(retry.getStatus()).isEqualTo(201);
        assertThat(retry.getContentAsString()).isEqualTo(first.getContentAsString()).contains(product);
        assertThat(retry.getContentType()).isEqualTo(first.getContentType());
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(ordersFor(product)).isEqualTo(1);
        verify(inventory, times(1)).reserve(anyString(), eq(product), anyInt(), anyString());
        assertThat(afterFirst).isLessThan(before);
        assertThat(payments.balance(id("testuser"))).isEqualTo(afterFirst);
    }

    @Test
    void withoutAKeyEveryCheckoutIsANewOrder() throws Exception {
        payments.give(id("testuser"), 50_000);
        String product = product();
        assertThat(send("/api/orders", TestTokens.buyer(), null, checkoutBody(product)).getStatus()).isEqualTo(201);
        assertThat(send("/api/orders", TestTokens.buyer(), null, checkoutBody(product)).getStatus()).isEqualTo(201);
        assertThat(ordersFor(product)).isEqualTo(2);
    }

    @Test
    void twoCheckoutsAtOncePlaceOneOrder() throws Exception {
        payments.give(id("testuser"), 50_000);
        String product = product();
        String key = newKey();
        CountDownLatch inFlight = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(inv -> {
            inFlight.countDown();
            assertThat(finish.await(20, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(inventory).reserve(anyString(), eq(product), anyInt(), anyString());

        CompletableFuture<MockHttpServletResponse> first = CompletableFuture.supplyAsync(() -> {
            try {
                return send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            assertThat(inFlight.await(20, TimeUnit.SECONDS)).isTrue();
            MockHttpServletResponse second = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
            assertThat(second.getStatus()).isEqualTo(409);
            assertThat(second.getHeader("Retry-After")).isNotNull();
            assertThat(second.getContentAsString()).contains("still being processed");
        } finally {
            finish.countDown();
        }
        assertThat(first.get(20, TimeUnit.SECONDS).getStatus()).isEqualTo(201);
        assertThat(ordersFor(product)).isEqualTo(1);
    }

    @Test
    void theSameKeyForADifferentRequestIs422AndChangesNothing() throws Exception {
        payments.give(id("testuser"), 50_000);
        String product = product();
        String key = newKey();
        assertThat(send("/api/orders", TestTokens.buyer(), key, checkoutBody(product)).getStatus()).isEqualTo(201);
        long balance = payments.balance(id("testuser"));

        String other = product();
        MockHttpServletResponse otherBody = send("/api/orders", TestTokens.buyer(), key, checkoutBody(other));
        assertThat(otherBody.getStatus()).isEqualTo(422);
        assertThat(otherBody.getContentAsString()).contains("\"status\":422", "Idempotency-Key", "/api/orders");
        assertThat(send("/api/returns", TestTokens.buyer(), key, checkoutBody(product)).getStatus())
                .as("same body, other endpoint").isEqualTo(422);
        assertThat(ordersFor(other)).isZero();
        assertThat(payments.balance(id("testuser"))).isEqualTo(balance);
    }

    @Test
    void keysBelongToOneUser() throws Exception {
        payments.give(id("testuser"), 50_000);
        payments.give(id("admin"), 50_000);
        String product = product();
        String key = newKey();
        send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
        MockHttpServletResponse other = send("/api/orders", TestTokens.admin(), key, checkoutBody(product));
        assertThat(other.getStatus()).isEqualTo(201);
        assertThat(other.getHeader("Idempotency-Replayed")).isNull();
        assertThat(ordersFor(product)).isEqualTo(2);
    }

    /** PLAN.md 8.4: paid, but MongoDB failed before the order was stored. The buyer tries again while it is recovered. */
    @Test
    void retryingACheckoutThatIsBeingRecoveredStillPlacesOneOrder() throws Exception {
        payments.give(id("testuser"), 50_000);
        String product = product();
        String key = newKey();
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("mongo")).when(orders).insert(any(Order.class));
        MockHttpServletResponse first = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
        assertThat(first.getStatus()).isEqualTo(504);
        assertThat(first.getContentAsString()).contains("still being confirmed");
        org.mockito.Mockito.reset(orders);

        MockHttpServletResponse retry = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
        assertThat(retry.getStatus()).isEqualTo(409);
        assertThat(retry.getHeader("Retry-After")).isNotNull();

        mongo.updateMulti(new Query(Criteria.where("lines.productId").is(product)),
                new org.springframework.data.mongodb.core.query.Update().set("touchedAt", new Date(0)), "checkouts");
        recovery.recover();
        assertThat(ordersFor(product)).isEqualTo(1);
    }

    @Test
    void aRetriedReturnOpensOneReturn() throws Exception {
        Order o = Orders.order(null, id("testuser"), id("seller"), EOrderStatus.DELIVERED);
        o.setOrderNumber("ORD-" + UUID.randomUUID());
        o.setDeliveredAt(new Date());
        o = orders.save(o);
        String body = "{\"orderId\":\"" + o.getId() + "\",\"items\":[{\"productId\":\"p-1\"}],\"reason\":\"Too small\"}";
        String key = newKey();

        MockHttpServletResponse first = send("/api/returns", TestTokens.buyer(), key, body);
        MockHttpServletResponse retry = send("/api/returns", TestTokens.buyer(), key, body);

        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(retry.getStatus()).as("without a key this is 400: already requested").isEqualTo(200);
        assertThat(retry.getContentAsString()).isEqualTo(first.getContentAsString());
        String orderId = o.getId();
        assertThat(returns.findByBuyerId(id("testuser"))).filteredOn(r -> orderId.equals(r.getOrderId()))
                .extracting(ReturnRequest::getOrderId).hasSize(1);
    }

    @Test
    void aRejectedRequestCanBeRetriedWithTheSameKeyOnceItCanSucceed() throws Exception {
        payments.give(id("testuser"), 50_000);
        String product = product();
        String key = newKey();
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Inventory service unavailable")).doNothing()
                .when(inventory).reserve(anyString(), eq(product), anyInt(), anyString());

        assertThat(send("/api/orders", TestTokens.buyer(), key, checkoutBody(product)).getStatus()).isEqualTo(503);
        MockHttpServletResponse retry = send("/api/orders", TestTokens.buyer(), key, checkoutBody(product));
        assertThat(retry.getStatus()).isEqualTo(201);
        assertThat(retry.getHeader("Idempotency-Replayed")).isNull();
        assertThat(ordersFor(product)).isEqualTo(1);
    }

    @Test
    void responsesAreKeptFor24Hours() throws Exception {
        String key = newKey();
        payments.give(id("testuser"), 50_000);
        send("/api/orders", TestTokens.buyer(), key, checkoutBody(product()));
        Long ttl = redis.getExpire("idempotency:" + id("testuser") + ":" + key, TimeUnit.SECONDS);
        assertThat(ttl).isBetween(Duration.ofHours(23).toSeconds(), Duration.ofHours(24).toSeconds());
    }

    @Test
    void theHeaderIsInTheApiDocsOfTheCoveredEndpointsOnly() throws Exception {
        String docs = mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        JsonNode paths = JsonMapper.builder().build().readTree(docs).path("paths");
        for (String path : List.of("/api/orders", "/api/returns")) {
            JsonNode op = paths.path(path).path("post");
            assertThat(op.path("parameters").toString()).as(path).contains("Idempotency-Key");
            assertThat(op.path("responses").has("409")).as(path).isTrue();
            assertThat(op.path("responses").has("422")).as(path).isTrue();
        }
        assertThat(paths.path("/api/orders/{id}/cancel").toString()).doesNotContain("Idempotency-Key");
    }

    @Test
    void withoutATokenTheKeyIsNeverLookedAt() throws Exception {
        String key = newKey();
        int status = mvc.perform(post("/api/orders").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(checkoutBody("p-1"))).andReturn().getResponse().getStatus();
        assertThat(status).isEqualTo(401);
        assertThat(redis.keys("idempotency:*" + key)).isEmpty();
    }
}
