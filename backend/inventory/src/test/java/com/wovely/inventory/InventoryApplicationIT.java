package com.wovely.inventory;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.inventory.support.AbstractMongoIT;
import com.wovely.inventory.support.TestTokens;

/** Smoke test for the inventory service test harness (Testcontainers Mongo + JWT helpers). */
class InventoryApplicationIT extends AbstractMongoIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    com.wovely.inventory.stock.StockLedger ledger;

    @Test
    void sellerEndpointWithoutTokenIsRejected() throws Exception {
        mvc.perform(get("/api/inventory/seller/{sellerId}", "any-seller"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void sellerTokenCanReadOwnInventory() throws Exception {
        mvc.perform(get("/api/inventory/seller/{sellerId}", TestTokens.SELLER_ID)
                .header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isOk());
    }

    /** PLAN.md 4.5 — the OpenAPI description is served without a token and documents real endpoints and auth. */
    @org.junit.jupiter.api.Test
    void openApiSpecIsPublished() throws Exception {
        mvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.openapi").value(org.hamcrest.Matchers.startsWith("3.")))
            .andExpect(jsonPath("$.paths['/api/inventory/seller/{sellerId}']").exists())
            .andExpect(jsonPath("$.paths['/internal/inventory/stock/{productId}/reserve']").exists())
            .andExpect(jsonPath("$.components.securitySchemes.bearerJwt.scheme").value("bearer"))
            .andExpect(jsonPath("$.servers[0].url").value("http://localhost:8090"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    /** PLAN.md 8.4: the ids an item remembers are bookkeeping, not something sellers see or views should load. */
    @Test
    void rememberedOperationsStayOutOfTheSellersView() throws Exception {
        String product = "p-" + java.util.UUID.randomUUID();
        ledger.init(product, TestTokens.SELLER_ID, 5, 2, null);
        ledger.reserve(product, TestTokens.SELLER_ID, 2, "checkout:o-1:0");

        String body = mvc.perform(get("/api/inventory/seller/{sellerId}/product/{productId}", TestTokens.SELLER_ID, product)
                .header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String all = mvc.perform(get("/api/inventory/seller/{sellerId}", TestTokens.SELLER_ID)
                .header("Authorization", TestTokens.bearer(TestTokens.seller())))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body + all).contains(product)
            .doesNotContain("recentOps").doesNotContain("checkout:o-1:0");
    }
}
