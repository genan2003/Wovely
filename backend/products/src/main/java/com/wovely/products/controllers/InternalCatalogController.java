package com.wovely.products.controllers;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.events.ProductChanged;
import com.wovely.products.messaging.ProductEventRelay;
import com.wovely.products.models.Product;

/**
 * Catalog snapshot for the search service's full reindex (PLAN.md 8.2). Internal API key only ({@code /internal/**}).
 * Pages by id, every status included: a hidden listing must keep its version in the new index, or a late older event
 * could put it back on sale. Each item carries the stock read model with its inventory version.
 */
@RestController
@RequestMapping("/internal/products")
public class InternalCatalogController {

    public static final int MAX_PAGE = 500;

    public record SnapshotItem(ProductChanged product, int stockQuantity, long stockVersion) {
    }

    /** {@code next} is the {@code after} value for the following page, or null after the last one. */
    public record SnapshotPage(List<SnapshotItem> items, String next) {
    }

    private final MongoTemplate mongo;
    private final ProductEventRelay relay;

    public InternalCatalogController(MongoTemplate mongo, ProductEventRelay relay) {
        this.mongo = mongo;
        this.relay = relay;
    }

    @GetMapping("/snapshot")
    public SnapshotPage snapshot(@RequestParam(required = false) String after,
            @RequestParam(defaultValue = "200") int limit) {
        int size = Math.max(1, Math.min(limit, MAX_PAGE));
        Query q = new Query().with(Sort.by("_id")).limit(size);
        if (after != null && !after.isBlank()) {
            q.addCriteria(where("_id").gt(after));
        }
        List<Product> page = mongo.find(q, Product.class);
        var ratings = relay.ratings(page.stream().map(Product::getId).toList());
        List<SnapshotItem> items = page.stream()
                .map(p -> new SnapshotItem(
                        ProductEventRelay.toEvent(p, ratings.getOrDefault(p.getId(), new ProductEventRelay.Rating(0, 0))),
                        p.getStockQuantity() == null ? 0 : p.getStockQuantity(),
                        p.getStockVersion() == null ? 0 : p.getStockVersion()))
                .toList();
        String next = page.size() < size ? null : page.get(page.size() - 1).getId();
        return new SnapshotPage(items, next);
    }
}
