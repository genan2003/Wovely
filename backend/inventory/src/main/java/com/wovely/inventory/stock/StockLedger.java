package com.wovely.inventory.stock;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.bson.Document;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.wovely.common.error.ApiException;
import com.wovely.inventory.models.InventoryItem;

/**
 * The only code that changes stock (PLAN.md 4.2, ADR 0001). Every operation is one atomic
 * {@code findAndModify} on the item document that also bumps {@code version} and sets
 * {@code outboxPending}: the change and its "must be published" mark can't diverge, even without
 * multi-document transactions. {@link StockEventRelay} publishes and clears the mark.
 *
 * <p>Callers that may repeat a request name it with an operation id (PLAN.md 8.4). The item remembers its last
 * {@value #REMEMBERED_OPS} operations in {@code recentOps}, written in that same update, so a repeat changes nothing
 * and a reservation can be {@link #undo undone} even if nobody knows whether it went through.
 */
@Service
public class StockLedger {

    /** Reservation attempts by outcome (PLAN.md 10.1): {@code reserved}, {@code insufficient}, {@code unknown_item}. */
    public static final String RESERVATIONS = "wovely.stock.reservations";

    static final int REMEMBERED_OPS = 500;
    /** {@code [{op, kind, quantity}]}; deliberately not a field of {@link InventoryItem}, which views load by the dozen. */
    static final String OPS = "recentOps";

    private enum OpKind { RESERVED, RELEASED, UNDONE }

    private final MongoTemplate mongo;
    private final MeterRegistry meters;

    public StockLedger(MongoTemplate mongo, MeterRegistry meters) {
        this.mongo = mongo;
        this.meters = meters;
    }

    private void countReservation(String outcome) {
        Counter.builder(RESERVATIONS).tag("outcome", outcome).description("Stock reservations by outcome")
                .register(meters).increment();
    }

    /** Product details shown in the seller's inventory views (not authoritative for anything). */
    public record Details(String productName, Long priceCents, String imageUrl, String category, String co2EmissionScore,
            String shippingMethod, Boolean isHandmade) {
    }

    /**
     * Registers a product's stock (idempotent). The initial quantity applies only when the item is
     * created; afterwards only details and the threshold are refreshed.
     */
    public InventoryItem init(String productId, String sellerId, int initialQuantity, Integer lowStockThreshold,
            Details d) {
        if (initialQuantity < 0) {
            throw ApiException.badRequest("initialQuantity must not be negative");
        }
        Update u = changed(new Update())
                .setOnInsert("stockQuantity", initialQuantity)
                .setOnInsert("createdAt", new Date())
                .set("isActive", true);
        if (lowStockThreshold != null) {
            u.set("lowStockThreshold", Math.max(0, lowStockThreshold));
        } else {
            u.setOnInsert("lowStockThreshold", 5);
        }
        if (d != null) {
            u.set("productName", d.productName()).set("priceCents", d.priceCents()).set("imageUrl", d.imageUrl())
                    .set("category", d.category()).set("co2EmissionScore", d.co2EmissionScore())
                    .set("shippingMethod", d.shippingMethod()).set("isHandmade", d.isHandmade());
        }
        return mongo.findAndModify(item(productId, sellerId), u,
                FindAndModifyOptions.options().upsert(true).returnNew(true), InventoryItem.class);
    }

    /** Takes stock for an order; 409 when not enough is left, 404 for an unknown/inactive item. */
    public InventoryItem reserve(String productId, String sellerId, int quantity) {
        return reserve(productId, sellerId, quantity, null);
    }

    /**
     * {@link #reserve(String, String, int)} that can be repeated: with an {@code operationId} seen before, the stock was
     * already taken and the item is returned as it is now. 409 if that operation was undone.
     */
    public InventoryItem reserve(String productId, String sellerId, int quantity, String operationId) {
        int qty = positive(quantity);
        Criteria enough = activeItem(productId, sellerId).and("stockQuantity").gte(qty);
        Update take = changed(new Update().inc("stockQuantity", -qty));
        InventoryItem updated = modify(once(enough, operationId), remember(take, operationId, OpKind.RESERVED, qty));
        if (updated != null) {
            countReservation("reserved");
            return updated;
        }
        Document earlier = operation(productId, sellerId, operationId);
        if (earlier != null) {
            if (OpKind.UNDONE.name().equals(earlier.getString("kind"))) {
                throw ApiException.conflict("This reservation was undone");
            }
            return repeated(productId, sellerId, earlier, OpKind.RESERVED, qty);
        }
        InventoryItem current = find(productId, sellerId)
                .filter(i -> !Boolean.FALSE.equals(i.getIsActive()))
                .orElse(null);
        if (current == null) {
            countReservation("unknown_item");
            throw ApiException.notFound("No stock record for product " + productId);
        }
        countReservation("insufficient");
        throw ApiException.conflict("Insufficient stock for product " + productId + " (available: "
                + current.getStockQuantity() + ", requested: " + qty + ")");
    }

    /** Gives reserved stock back (cancel, refund, return, order edit). Works for archived items too. */
    public InventoryItem release(String productId, String sellerId, int quantity) {
        return release(productId, sellerId, quantity, null);
    }

    /** {@link #release(String, String, int)} that can be repeated: the same {@code operationId} gives stock back once. */
    public InventoryItem release(String productId, String sellerId, int quantity, String operationId) {
        int qty = positive(quantity);
        Update give = changed(new Update().inc("stockQuantity", qty));
        InventoryItem updated = modify(once(itemIs(productId, sellerId), operationId),
                remember(give, operationId, OpKind.RELEASED, qty));
        if (updated != null) {
            return updated;
        }
        Document earlier = operation(productId, sellerId, operationId);
        if (earlier == null) {
            throw ApiException.notFound("No stock record for product " + productId);
        }
        return repeated(productId, sellerId, earlier, OpKind.RELEASED, qty);
    }

    /**
     * Undoes the reservation {@code operationId}: gives back exactly what it took, once. If it never arrived, the id is
     * marked so that it is refused should it still come. Either way the stock is as if it had never been asked for.
     */
    public InventoryItem undo(String productId, String sellerId, String operationId) {
        // A reservation can land between the look and the update; then the update misses and we look again
        for (int attempt = 0; attempt < 5; attempt++) {
            InventoryItem current = find(productId, sellerId)
                    .orElseThrow(() -> ApiException.notFound("No stock record for product " + productId));
            Document earlier = operation(productId, sellerId, operationId);
            InventoryItem updated;
            if (earlier == null) {
                updated = modify(once(itemIs(productId, sellerId), operationId),
                        remember(new Update(), operationId, OpKind.UNDONE, 0)); // stock unchanged: nothing to publish
            } else if (OpKind.UNDONE.name().equals(earlier.getString("kind"))) {
                return current;
            } else if (OpKind.RESERVED.name().equals(earlier.getString("kind"))) {
                updated = modify(itemIs(productId, sellerId).and(OPS)
                                .elemMatch(where("op").is(operationId).and("kind").is(OpKind.RESERVED.name())),
                        changed(new Update().inc("stockQuantity", earlier.getInteger("quantity"))
                                .set(OPS + ".$.kind", OpKind.UNDONE.name())));
            } else {
                throw reusedId();
            }
            if (updated != null) {
                return updated;
            }
        }
        throw ApiException.conflict("Stock of product " + productId + " is changing too fast; try again");
    }

    /** Seller adds new units. */
    public InventoryItem restock(String productId, String sellerId, int quantity) {
        return apply(productId, sellerId,
                changed(new Update().inc("stockQuantity", positive(quantity)).set("lastRestockedAt", new Date())));
    }

    /** Seller sets the absolute level (stock count). */
    public InventoryItem setLevel(String productId, String sellerId, int quantity) {
        if (quantity < 0) {
            throw ApiException.badRequest("quantity must not be negative");
        }
        return apply(productId, sellerId, changed(new Update().set("stockQuantity", quantity)));
    }

    /** Listing archived: keep the record (returns may still release stock) but stop selling it. */
    public InventoryItem deactivate(String productId, String sellerId) {
        return apply(productId, sellerId, changed(new Update().set("isActive", false)));
    }

    public Optional<InventoryItem> find(String productId, String sellerId) {
        return Optional.ofNullable(mongo.findOne(item(productId, sellerId), InventoryItem.class));
    }

    private InventoryItem apply(String productId, String sellerId, Update u) {
        InventoryItem updated = modify(itemIs(productId, sellerId), u);
        if (updated == null) {
            throw ApiException.notFound("No stock record for product " + productId);
        }
        return updated;
    }

    private InventoryItem modify(Criteria which, Update change) {
        return mongo.findAndModify(withoutOps(query(which)), change, FindAndModifyOptions.options().returnNew(true),
                InventoryItem.class);
    }

    // ------------------------------------------------------------------ operation ids

    private static Criteria once(Criteria which, String operationId) {
        return operationId == null ? which : which.and(OPS + ".op").ne(operationId);
    }

    private static Update remember(Update u, String operationId, OpKind kind, int quantity) {
        if (operationId != null) {
            u.push(OPS).slice(-REMEMBERED_OPS)
                    .each(new Document("op", operationId).append("kind", kind.name()).append("quantity", quantity));
        }
        return u;
    }

    private Document operation(String productId, String sellerId, String operationId) {
        if (operationId == null) {
            return null;
        }
        Query q = query(itemIs(productId, sellerId));
        q.fields().elemMatch(OPS, where("op").is(operationId));
        Document item = mongo.findOne(q, Document.class, mongo.getCollectionName(InventoryItem.class));
        return item == null ? null : item.getList(OPS, Document.class, List.of()).stream().findFirst().orElse(null);
    }

    private InventoryItem repeated(String productId, String sellerId, Document earlier, OpKind kind, int quantity) {
        if (!kind.name().equals(earlier.getString("kind")) || earlier.getInteger("quantity") != quantity) {
            throw reusedId();
        }
        return find(productId, sellerId).orElseThrow();
    }

    private static ApiException reusedId() {
        return ApiException.conflict("This operation id was already used for a different stock change");
    }

    // ------------------------------------------------------------------ queries

    private static Query withoutOps(Query q) {
        q.fields().exclude(OPS);
        return q;
    }

    private static Query item(String productId, String sellerId) {
        return withoutOps(query(itemIs(productId, sellerId)));
    }

    private static Criteria itemIs(String productId, String sellerId) {
        return where("productId").is(productId).and("sellerId").is(sellerId);
    }

    private static Criteria activeItem(String productId, String sellerId) {
        return itemIs(productId, sellerId).and("isActive").ne(false);
    }

    /** Every change: new version, pending publication. */
    private static Update changed(Update u) {
        return u.inc("version", 1).set("outboxPending", true).set("updatedAt", new Date());
    }

    private static int positive(int quantity) {
        if (quantity <= 0) {
            throw ApiException.badRequest("Valid quantity is required");
        }
        return quantity;
    }
}
