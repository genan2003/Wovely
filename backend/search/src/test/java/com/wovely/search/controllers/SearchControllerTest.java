package com.wovely.search.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.wovely.common.error.ApiException;
import com.wovely.search.index.OpenSearchHttp;
import com.wovely.search.payload.SearchResult;
import com.wovely.search.services.ReindexService;
import com.wovely.search.services.SearchQuery;
import com.wovely.search.services.SearchService;
import com.wovely.search.support.SecuredWebMvcTest;
import com.wovely.search.support.TestTokens;

/** PLAN.md 8.2: public search, validation, 503 when OpenSearch is down, and who may reindex. */
@WebMvcTest({ SearchController.class, ReindexController.class })
class SearchControllerTest extends SecuredWebMvcTest {

    @MockitoBean SearchService search;
    @MockitoBean ReindexService reindex;

    private static final SearchResult EMPTY = new SearchResult(0, 0, 24, "newest", List.of(),
            new SearchResult.Facets(List.of(), List.of(), List.of(), List.of(), List.of()));

    private static ReindexService.Status running() {
        return new ReindexService.Status(ReindexService.State.RUNNING, "admin", "wovely-listings-1", 0, Instant.now(),
                null, null);
    }

    @Test
    void searchIsPublicAndPassesEveryFilter() throws Exception {
        SearchResult.Hit hit = new SearchResult.Hit("p-1", "Pulover", "seller-1", new BigDecimal("150.00"), 15_000,
                List.of(Map.of("alt", "A jumper")), "Sibiu", "Sibiu", "Clothing", "Clothing > Women", "ZERO", true,
                true, 4.5, 2, true, 1.2);
        when(search.search(any())).thenReturn(new SearchResult(1, 0, 24, "relevance", List.of(hit),
                new SearchResult.Facets(List.of(new SearchResult.Bucket("Clothing", 1)), List.of(), List.of(),
                        List.of(), List.of())));

        mvc.perform(get("/api/search").param("q", "pulovr").param("category", "Clothing", "Home")
                .param("material", "wool").param("deliveryEmission", "LOW").param("minPrice", "10")
                .param("near", "45.79,24.15").param("radiusKm", "30").param("inStock", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value("p-1"))
            .andExpect(jsonPath("$.items[0].price").value(150.00))
            .andExpect(jsonPath("$.items[0].priceCents").value(15000))
            .andExpect(jsonPath("$.items[0].distanceKm").value(1.2))
            .andExpect(jsonPath("$.facets.category[0].value").value("Clothing"));

        ArgumentCaptor<SearchQuery> q = ArgumentCaptor.forClass(SearchQuery.class);
        verify(search).search(q.capture());
        org.assertj.core.api.Assertions.assertThat(q.getValue().categories()).containsExactly("Clothing", "Home");
        org.assertj.core.api.Assertions.assertThat(q.getValue().emissionLevels()).containsExactly("ZERO", "LOW");
        org.assertj.core.api.Assertions.assertThat(q.getValue().minCents()).isEqualTo(1_000L);
        org.assertj.core.api.Assertions.assertThat(q.getValue().inStock()).isTrue();
    }

    @Test
    void invalidParametersAre400WithTheUsualErrorBody() throws Exception {
        mvc.perform(get("/api/search").param("radiusKm", "10"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.status").value(400))
            .andExpect(jsonPath("$.message").value("radiusKm needs near=lat,lon"))
            .andExpect(jsonPath("$.path").value("/api/search"));
        mvc.perform(get("/api/search").param("minPrice", "abc")).andExpect(status().isBadRequest());
        verify(search, never()).search(any());
    }

    @Test
    void openSearchDownIs503WithoutLeakingDetails() throws Exception {
        when(search.search(any())).thenThrow(new OpenSearchHttp.OpenSearchException(503, "unavailable",
                "OpenSearch unreachable: Connection refused to http://opensearch:9200"));
        mvc.perform(get("/api/search"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string("Retry-After", "5"))
            .andExpect(jsonPath("$.message").value("Search is temporarily unavailable"));
    }

    @Test
    void suggestIsPublic() throws Exception {
        when(search.suggest(anyString(), anyInt())).thenReturn(List.of(new SearchResult.Suggestion("p-1", "Pulover")));
        mvc.perform(get("/api/search/suggest").param("q", "pul"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("Pulover"));
    }

    @Test
    void reindexNeedsAnAdmin() throws Exception {
        mvc.perform(post("/api/admin/search/reindex")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.seller())))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.buyer())))
            .andExpect(status().isForbidden());
        verify(reindex, never()).start(anyString());
    }

    @Test
    void adminStartsAReindexAndSeesItsStatus() throws Exception {
        when(reindex.start("admin")).thenReturn(running());
        when(reindex.status()).thenReturn(running());
        mvc.perform(post("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.state").value("RUNNING"));
        mvc.perform(get("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.index").value("wovely-listings-1"));
    }

    @Test
    void secondReindexIs409() throws Exception {
        when(reindex.start("admin")).thenThrow(ApiException.conflict("A reindex is already running"));
        mvc.perform(post("/api/admin/search/reindex").header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isConflict());
    }

    @Test
    void internalReindexNeedsTheServiceKeyNotAUserToken() throws Exception {
        when(reindex.start("internal")).thenReturn(running());
        mvc.perform(post("/internal/search/reindex").header(AUTH, bearer(TestTokens.admin())))
            .andExpect(status().isForbidden());
        mvc.perform(post("/internal/search/reindex").header(INTERNAL_HEADER, "wrong"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/search/reindex").header(INTERNAL_HEADER, INTERNAL_KEY))
            .andExpect(status().isAccepted());
    }

    @Test
    void anythingElseIsDenied() throws Exception {
        mvc.perform(post("/api/search").header(AUTH, bearer(TestTokens.admin()))).andExpect(status().isForbidden());
    }

    @Test
    void expiredTokenOnAdminRouteIs401() throws Exception {
        mvc.perform(post("/api/admin/search/reindex")
                .header(AUTH, bearer(TestTokens.expired("admin", TestTokens.ADMIN_ID, "ROLE_ADMIN"))))
            .andExpect(status().isUnauthorized());
    }
}
