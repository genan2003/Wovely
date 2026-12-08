package com.wovely.search.controllers;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.search.payload.SearchResult;
import com.wovely.search.services.SearchQuery;
import com.wovely.search.services.SearchService;

/**
 * Public catalog search (PLAN.md 8.2). Every parameter is optional; repeated {@code category} and {@code material}
 * values are OR-ed within the facet. When the search service is down the SPA falls back to {@code GET /api/products}.
 */
@RestController
@RequestMapping("/api/search")
public class SearchController {

    private final SearchService search;

    public SearchController(SearchService search) {
        this.search = search;
    }

    @GetMapping
    public SearchResult search(@RequestParam(required = false) String q,
            @RequestParam(name = "category", required = false) List<String> categories,
            @RequestParam(required = false) String categoryPath,
            @RequestParam(name = "material", required = false) List<String> materials,
            @RequestParam(required = false) String deliveryEmission,
            @RequestParam(required = false) BigDecimal minPrice,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(required = false) Double minRating,
            @RequestParam(required = false) Boolean handmade,
            @RequestParam(required = false) Boolean localPickup,
            @RequestParam(required = false) Boolean inStock,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String near,
            @RequestParam(required = false) Double radiusKm,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return search.search(SearchQuery.of(q, categories, categoryPath, materials, deliveryEmission, minPrice,
                maxPrice, minRating, handmade, localPickup, inStock, city, near, radiusKm, sort, page, size));
    }

    /** Listing names for the search box. */
    @GetMapping("/suggest")
    public List<SearchResult.Suggestion> suggest(@RequestParam(required = false) String q,
            @RequestParam(defaultValue = "6") int limit) {
        return search.suggest(q, limit);
    }
}
