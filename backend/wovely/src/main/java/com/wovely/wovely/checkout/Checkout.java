package com.wovely.wovely.checkout;

import java.util.Date;
import java.util.List;

import org.bson.Document;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;

/**
 * A checkout in progress (PLAN.md 8.4, ADR 0010). It has the id the order will get, and everything needed to finish or
 * undo it if core dies: the future order, and which steps were tried.
 *
 * <pre>
 * RESERVING ──► HOLDING ──► CONFIRMING ──► DONE
 *     └────────────┴──► COMPENSATING ──► FAILED
 * </pre>
 */
@org.springframework.data.mongodb.core.mapping.Document(collection = "checkouts")
@CompoundIndex(name = "state_touched", def = "{'state': 1, 'touchedAt': 1}")
public class Checkout {

    public enum State {
        /** Taking stock, line by line. */
        RESERVING,
        /** Asking payments to hold the money. */
        HOLDING,
        /** The money is held: from here the order will be placed, whatever happens. */
        CONFIRMING,
        DONE,
        /** Giving money and stock back; repeated until both services have accepted. */
        COMPENSATING,
        FAILED
    }

    public record Line(String productId, int quantity) {
    }

    @Id
    private String id;
    private State state;
    private String sellerId;
    private List<Line> lines;
    /** Reservations that were sent, so maybe carried out. */
    private int linesTried;
    /** The hold was sent, so maybe carried out. */
    private boolean holdTried;
    /** The order to insert, as it will be stored; removed at the end. */
    private Document draft;
    private Date createdAt;
    /** Last sign of life; recovery takes over when it gets old. */
    private Date touchedAt;
    /** Finished checkouts are kept for a week for support questions. */
    @Indexed(name = "finished_ttl", expireAfter = "7d")
    private Date finishedAt;

    static Checkout start(String id, String sellerId, List<Line> lines, Document draft, Date now) {
        Checkout c = new Checkout();
        c.id = id;
        c.state = State.RESERVING;
        c.sellerId = sellerId;
        c.lines = lines;
        c.draft = draft;
        c.createdAt = now;
        c.touchedAt = now;
        return c;
    }

    public String getId() { return id; }
    public State getState() { return state; }
    public String getSellerId() { return sellerId; }
    public List<Line> getLines() { return lines; }
    public int getLinesTried() { return linesTried; }
    public boolean isHoldTried() { return holdTried; }
    public Document getDraft() { return draft; }
    public Date getCreatedAt() { return createdAt; }
    public Date getTouchedAt() { return touchedAt; }
    public Date getFinishedAt() { return finishedAt; }

    /** Names the reservation of one product for this checkout at inventory. */
    public String operationId(Line line) {
        return "checkout:" + id + ":" + line.productId();
    }
}
