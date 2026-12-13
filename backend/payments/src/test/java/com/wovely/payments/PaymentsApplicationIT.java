package com.wovely.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.DriverManager;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.payments.support.AbstractPostgresIT;
import com.wovely.payments.support.TestTokens;

/** The service over HTTP on a real database: top up, hold, and the published API description. */
class PaymentsApplicationIT extends AbstractPostgresIT {

    @Autowired MockMvc mvc;

    private final String buyer = "http-" + UUID.randomUUID();
    private final String token = TestTokens.bearer(TestTokens.token("someone", buyer, "ROLE_USER"));

    private MockHttpServletResponse topUp(String key, String amount) throws Exception {
        return mvc.perform(post("/api/wallet/top-up").header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}")).andReturn().getResponse();
    }

    @Test
    void aRetriedTopUpIsCreditedOnceAndAHoldTakesItFromTheWallet() throws Exception {
        String key = UUID.randomUUID().toString();
        MockHttpServletResponse first = topUp(key, "25.00");
        MockHttpServletResponse retry = topUp(key, "25.00");
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(retry.getContentAsString()).isEqualTo(first.getContentAsString());
        assertThat(retry.getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(topUp(key, "26.00").getStatus()).isEqualTo(422);

        String hold = "{\"orderNumber\":\"ORD-9\",\"buyerId\":\"" + buyer + "\",\"sellerId\":\"s\",\"amountCents\":2000}";
        mvc.perform(put("/internal/payments/orders/" + UUID.randomUUID() + "/hold")
                .header("X-Internal-Api-Key", "test-internal-key").contentType(MediaType.APPLICATION_JSON).content(hold))
            .andExpect(status().isOk());

        mvc.perform(get("/api/wallet").header("Authorization", token))
            .andExpect(jsonPath("$.balanceCents").value(500)).andExpect(jsonPath("$.balance").value(5.0));
        mvc.perform(get("/api/wallet/transactions").header("Authorization", token))
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].type").value("PAYMENT"))
            .andExpect(jsonPath("$[1].type").value("TOP_UP"));
    }

    @Test
    void openApiSpecIsPublished() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
            .andExpect(jsonPath("$.paths['/api/wallet/top-up'].post.parameters[0].name").value("Idempotency-Key"))
            .andExpect(jsonPath("$.paths['/api/wallet/top-up'].post.parameters[0].required").value(false))
            .andExpect(jsonPath("$.paths['/internal/payments/orders/{orderId}/hold']").exists())
            .andExpect(jsonPath("$.paths['/api/admin/payments/trial-balance']").exists());
    }

    /** PostgreSQL restarts under a pooled connection: 503 "try again", never 500, and the next request works. */
    @Test
    void aConnectionThatDiesMidRequestIs503() throws Exception {
        mvc.perform(get("/api/wallet").header("Authorization", token)).andExpect(status().isOk());
        try (var admin = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                var kill = admin.createStatement()) {
            kill.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE pid <> pg_backend_pid() AND usename IS NOT NULL");
        }
        mvc.perform(get("/api/wallet").header("Authorization", token))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().exists("Retry-After"));
        Thread.sleep(600); // the pool checks connections that were idle for over 500 ms
        mvc.perform(get("/api/wallet").header("Authorization", token)).andExpect(status().isOk());
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }
}
