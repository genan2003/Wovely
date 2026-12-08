package com.wovely.search.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.wovely.common.error.ApiException;

/** PLAN.md 8.2: request parameters are validated and normalised before any query reaches OpenSearch. */
class SearchQueryTest {

    private static SearchQuery of(String q, String emission, BigDecimal min, BigDecimal max, Double rating,
            String near, Double radius, String sort, Integer page, Integer size) {
        return SearchQuery.of(q, null, null, null, emission, min, max, rating, null, null, null, null, near, radius,
                sort, page, size);
    }

    private static SearchQuery plain() {
        return of(null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void defaultsAreNewestFirstPageOfTwentyFour() {
        SearchQuery q = plain();
        assertThat(q.sort()).isEqualTo(SearchQuery.Sort.NEWEST);
        assertThat(q.page()).isZero();
        assertThat(q.size()).isEqualTo(SearchQuery.DEFAULT_SIZE);
        assertThat(q.q()).isNull();
        assertThat(q.categories()).isEmpty();
        assertThat(q.emissionLevels()).isEmpty();
    }

    @Test
    void textDefaultsToRelevanceAndNearToDistance() {
        assertThat(of(" pulover ", null, null, null, null, null, null, null, null, null).sort())
            .isEqualTo(SearchQuery.Sort.RELEVANCE);
        assertThat(of(null, null, null, null, null, "45.79,24.15", null, null, null, null).sort())
            .isEqualTo(SearchQuery.Sort.DISTANCE);
        assertThat(of("  ", null, null, null, null, null, null, null, null, null).q()).isNull();
    }

    @Test
    void emissionCeilingExpandsToTheCleanerLevels() {
        assertThat(of(null, "zero", null, null, null, null, null, null, null, null).emissionLevels()).containsExactly("ZERO");
        assertThat(of(null, "LOW", null, null, null, null, null, null, null, null).emissionLevels())
            .containsExactly("ZERO", "LOW");
        assertThat(of(null, "STANDARD", null, null, null, null, null, null, null, null).emissionLevels()).isEmpty();
    }

    @Test
    void pricesBecomeCents() {
        SearchQuery q = of(null, null, new BigDecimal("12.50"), new BigDecimal("100"), null, null, null, null, null, null);
        assertThat(q.minCents()).isEqualTo(1_250L);
        assertThat(q.maxCents()).isEqualTo(10_000L);
    }

    @Test
    void facetValuesAreTrimmedDeduplicatedAndCapped() {
        List<String> many = new java.util.ArrayList<>(List.of(" wool ", "wool", "", "linen"));
        for (int i = 0; i < 40; i++) many.add("m" + i);
        SearchQuery q = SearchQuery.of(null, List.of("Home", " "), null, many, null, null, null, null, true, false,
                null, " Sibiu ", null, null, "price-asc", 2, 10);
        assertThat(q.categories()).containsExactly("Home");
        assertThat(q.materials()).hasSize(20).startsWith("wool", "linen");
        assertThat(q.city()).isEqualTo("Sibiu");
        assertThat(q.handmade()).isTrue();
        assertThat(q.sort()).isEqualTo(SearchQuery.Sort.PRICE_ASC);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "bad emission           | MEDIUM |      |      |     |              |      |          |     |     ",
        "min above max          |        | 50   | 10   |     |              |      |          |     |     ",
        "negative price         |        | -1   |      |     |              |      |          |     |     ",
        "rating above five      |        |      |      | 5.5 |              |      |          |     |     ",
        "near not a pair        |        |      |      |     | 45.7         |      |          |     |     ",
        "near not numbers       |        |      |      |     | a,b          |      |          |     |     ",
        "near off the map       |        |      |      |     | 95,10        |      |          |     |     ",
        "radius without near    |        |      |      |     |              | 10   |          |     |     ",
        "radius too large       |        |      |      |     | 45,24        | 5000 |          |     |     ",
        "distance without near  |        |      |      |     |              |      | distance |     |     ",
        "unknown sort           |        |      |      |     |              |      | cheapest |     |     ",
        "negative page          |        |      |      |     |              |      |          | -1  |     ",
        "page too deep          |        |      |      |     |              |      |          | 101 |     ",
        "size zero              |        |      |      |     |              |      |          |     | 0   ",
        "size too large         |        |      |      |     |              |      |          |     | 101 " })
    void invalidParametersAre400(String name, String emission, BigDecimal min, BigDecimal max, Double rating,
            String near, Double radius, String sort, Integer page, Integer size) {
        assertThatThrownBy(() -> of(null, emission, min, max, rating, near, radius, sort, page, size))
            .isInstanceOf(ApiException.class)
            .hasFieldOrPropertyWithValue("status", org.springframework.http.HttpStatus.BAD_REQUEST);
    }

    @Test
    void overlongQueryIs400() {
        assertThatThrownBy(() -> of("x".repeat(201), null, null, null, null, null, null, null, null, null))
            .isInstanceOf(ApiException.class);
    }
}
