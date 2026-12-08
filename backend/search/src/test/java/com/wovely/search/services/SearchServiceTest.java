package com.wovely.search.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.OpenSearchHttp;
import com.wovely.search.payload.SearchResult;

/** PLAN.md 8.2: the OpenSearch request a search turns into, and how the answer is mapped back. */
class SearchServiceTest {

    private static JsonNode json(Object o) {
        return OpenSearchHttp.JSON.valueToTree(o);
    }

    private static SearchQuery query(String q, List<String> categories, List<String> materials, String emission,
            String near, Double radius, String sort) {
        return SearchQuery.of(q, categories, null, materials, emission, null, null, null, null, null, null, null, near,
                radius, sort, null, null);
    }

    @Test
    void onlyListingsForSaleAreEverSearched() {
        JsonNode body = json(SearchService.body(query(null, null, null, null, null, null, null)));
        assertThat(body.at("/query/bool/filter/0/term/forSale").asBoolean()).isTrue();
        assertThat(body.has("post_filter")).isFalse();
    }

    @Test
    void textIsFuzzyAndBoostsANamePhrase() {
        JsonNode text = json(SearchService.textQuery("pulovr lana"));
        JsonNode multi = text.at("/bool/should/0/multi_match");
        assertThat(multi.path("fuzziness").asText()).isEqualTo("AUTO");
        assertThat(multi.path("fields").toString()).contains("name.ro", "name.en", "materials.text");
        assertThat(text.at("/bool/should/1/match_phrase/name/query").asText()).isEqualTo("pulovr lana");
    }

    @Test
    void facetFiltersArePostFiltersAndEachFacetIgnoresItsOwnFilter() {
        JsonNode body = json(SearchService.body(query(null, List.of("Home"), List.of("wool"), "LOW", null, null, null)));
        assertThat(body.at("/post_filter/bool/filter").size()).isEqualTo(3);
        // the materials facet is counted under category + emission but not under materials itself
        String materialsFilter = body.at("/aggs/materials/filter").toString();
        assertThat(materialsFilter).contains("\"category\":[\"Home\"]").contains("ZERO").doesNotContain("wool");
        String categoryFilter = body.at("/aggs/category/filter").toString();
        assertThat(categoryFilter).contains("wool").doesNotContain("Home");
    }

    @Test
    void nearWithRadiusFiltersAndSortsByDistance() {
        JsonNode body = json(SearchService.body(query(null, null, null, null, "45.79,24.15", 25.0, null)));
        assertThat(body.at("/query/bool/filter/1/geo_distance/distance").asText()).isEqualTo("25.0km");
        assertThat(body.at("/sort/0/_geo_distance/location/lat").asDouble()).isEqualTo(45.79);
        assertThat(body.at("/sort/0/_geo_distance/order").asText()).isEqualTo("asc");
    }

    @Test
    void everySortEndsWithATieBreakerForStablePages() {
        for (String s : List.of("relevance", "newest", "price_asc", "price_desc", "rating")) {
            List<Object> sort = SearchService.sort(query("x", null, null, null, null, null, s));
            assertThat(sort.get(sort.size() - 1)).isEqualTo(Map.of("productId", "asc"));
        }
        assertThat(SearchService.sort(query("x", null, null, null, null, null, "price_desc")).get(0))
            .isEqualTo(Map.of("priceCents", "desc"));
    }

    @Test
    void pagingUsesFromAndSize() {
        SearchQuery q = SearchQuery.of(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, 3, 10);
        JsonNode body = json(SearchService.body(q));
        assertThat(body.path("from").asInt()).isEqualTo(30);
        assertThat(body.path("size").asInt()).isEqualTo(10);
    }

    @Test
    void hitsAndFacetsAreMappedWithPricesInRonAndDistance() {
        OpenSearchHttp os = mock(OpenSearchHttp.class);
        IndexManager indices = mock(IndexManager.class);
        when(indices.alias()).thenReturn("wovely-listings");
        Map<String, Object> source = Map.of("productId", "p-1", "name", "Pulover", "priceCents", 15_050,
                "location", Map.of("lat", 45.80, "lon", 24.15), "cover", Map.of("mediaId", "m-1", "alt", "A jumper"),
                "ratingAverage", 4.5, "reviewCount", 2, "inStock", true, "handmade", true);
        Map<String, Object> res = Map.of(
                "hits", Map.of("total", Map.of("value", 1), "hits", List.of(Map.of("_source", source))),
                "aggregations", Map.of(
                        "materials", Map.of("values", Map.of("buckets", List.of(Map.of("key", "wool", "doc_count", 3)))),
                        "price", Map.of("values", Map.of("buckets",
                                List.of(Map.of("key", "100-250", "from", 10_000.0, "to", 25_000.0, "doc_count", 1)))),
                        "rating", Map.of("values", Map.of("buckets", List.of(Map.of("key", "4+", "from", 4.0, "doc_count", 1))))));
        when(os.post(eq("/wovely-listings/_search"), any())).thenReturn(json(res));

        SearchResult r = new SearchService(os, indices).search(query(null, null, null, null, "45.79,24.15", null, null));

        assertThat(r.total()).isEqualTo(1);
        assertThat(r.sort()).isEqualTo("distance");
        SearchResult.Hit hit = r.items().get(0);
        assertThat(hit.price()).isEqualByComparingTo(new BigDecimal("150.50"));
        assertThat(hit.priceCents()).isEqualTo(15_050);
        assertThat(hit.distanceKm()).isEqualTo(1.1);
        assertThat(hit.images()).hasSize(1);
        assertThat(hit.images().get(0)).containsEntry("alt", "A jumper");
        assertThat(hit.inStock()).isTrue();
        assertThat(r.facets().materials()).containsExactly(new SearchResult.Bucket("wool", 3));
        assertThat(r.facets().price()).containsExactly(new SearchResult.Range("100-250", 100.0, 250.0, 1));
        assertThat(r.facets().rating().get(0).to()).isNull();
        assertThat(r.facets().category()).isEmpty();
    }

    @Test
    void suggestionsAreForSaleOnlyAndEmptyInputAsksNothing() {
        OpenSearchHttp os = mock(OpenSearchHttp.class);
        IndexManager indices = mock(IndexManager.class);
        when(indices.alias()).thenReturn("wovely-listings");
        when(os.post(eq("/wovely-listings/_search"), any())).thenReturn(json(Map.of("hits", Map.of("hits",
                List.of(Map.of("_source", Map.of("productId", "p-1", "name", "Pulover gri")))))));
        SearchService service = new SearchService(os, indices);

        assertThat(service.suggest("  ", 5)).isEmpty();
        assertThat(service.suggest("pul", 50)).containsExactly(new SearchResult.Suggestion("p-1", "Pulover gri"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(os).post(eq("/wovely-listings/_search"), body.capture());
        JsonNode sent = json(body.getValue());
        assertThat(sent.path("size").asInt()).isEqualTo(10);
        assertThat(sent.at("/query/bool/filter/0/term/forSale").asBoolean()).isTrue();
    }

    @Test
    void haversineMatchesAKnownDistance() {
        // Sibiu → Cluj-Napoca, about 115 km as the crow flies
        assertThat(SearchService.haversineKm(45.7983, 24.1256, 46.7712, 23.6236)).isBetween(110.0, 120.0);
    }
}
