package com.wovely.wovely.models;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.mongodb.core.index.Indexed;

/**
 * A disagreement about an order, stored inside it (PLAN.md 9.2, ADR 0018): its state, the order's status and what happens
 * to the money are one save. While it is active the order is {@code DISPUTED}; only DisputeService changes it.
 */
public class Dispute {

    @Indexed(sparse = true)
    private EDisputeState state;
    private EDisputeReason reason;
    /** BUYER or ADMIN. */
    private String openedBy;
    private Date openedAt;
    private Date respondBy;
    private boolean sellerSilent;
    /** The order's status before, given back on withdrawal. */
    private EOrderStatus previousStatus;
    private List<DisputeMessage> messages = new ArrayList<>();
    /** When each role's messages were last announced to the others (DisputeChanged.MESSAGE). */
    private Map<String, Date> announced = new HashMap<>();
    private Date decidedAt;
    private String decidedBy;
    /** What the buyer got back when it ended; null if nothing. */
    private Long refundCents;
    private String explanation;

    public boolean isActive() { return state != null && state.isActive(); }
    public boolean isDecided() { return state != null && state.isFinal(); }

    public EDisputeState getState() { return state; }
    public void setState(EDisputeState state) { this.state = state; }
    public EDisputeReason getReason() { return reason; }
    public void setReason(EDisputeReason reason) { this.reason = reason; }
    public String getOpenedBy() { return openedBy; }
    public void setOpenedBy(String openedBy) { this.openedBy = openedBy; }
    public Date getOpenedAt() { return openedAt; }
    public void setOpenedAt(Date openedAt) { this.openedAt = openedAt; }
    public Date getRespondBy() { return respondBy; }
    public void setRespondBy(Date respondBy) { this.respondBy = respondBy; }
    public boolean isSellerSilent() { return sellerSilent; }
    public void setSellerSilent(boolean sellerSilent) { this.sellerSilent = sellerSilent; }
    public EOrderStatus getPreviousStatus() { return previousStatus; }
    public void setPreviousStatus(EOrderStatus previousStatus) { this.previousStatus = previousStatus; }
    public List<DisputeMessage> getMessages() { return messages; }
    public void setMessages(List<DisputeMessage> messages) { this.messages = messages == null ? new ArrayList<>() : new ArrayList<>(messages); }
    public Map<String, Date> getAnnounced() { return announced == null ? Map.of() : announced; }
    public Date getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Date decidedAt) { this.decidedAt = decidedAt; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Long getRefundCents() { return refundCents; }
    public void setRefundCents(Long refundCents) { this.refundCents = refundCents; }
    public String getExplanation() { return explanation; }
    public void setExplanation(String explanation) { this.explanation = explanation; }
}
