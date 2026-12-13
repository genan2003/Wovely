package com.wovely.notifications.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.wovely.common.events.DisputeChanged;
import com.wovely.common.events.ListingModerated;
import com.wovely.common.events.MessageSent;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.PenaltyApplied;
import com.wovely.common.events.ReturnStatusChanged;
import com.wovely.notifications.models.ENotificationType;

/**
 * Decides who hears about an event and with which text (PLAN.md 8.3). Nobody is told about their own action, and
 * steps nobody needs to act on (an order moving to PROCESSING, a return under inspection) tell nobody.
 */
@Component
public class NotificationRouter {

    static final String BUYER_ORDERS = "/cart?tab=shipped";
    static final String SELLER_ORDERS = "/seller/orders";

    /** The same in both languages; the marketplace is Romanian, whatever the server's time zone. */
    private static final java.time.format.DateTimeFormatter DEADLINE = java.time.format.DateTimeFormatter
            .ofPattern("dd.MM.yyyy, HH:mm").withZone(java.time.ZoneId.of("Europe/Bucharest"));

    private static final Set<String> BUYER_HEARS = Set.of("CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED", "REFUNDED");
    private static final Set<String> SELLER_HEARS = Set.of("PENDING", "CANCELLED", "COMPLETED", "REFUNDED");
    private static final Set<String> RETURN_BUYER_HEARS = Set.of("ARRIVED", "REFUNDED", "DENIED");

    /** Every text this router can ask for; each needs a title and a body in every language. */
    public static final List<String> TEMPLATE_KEYS = List.of(
            "order.pending.seller", "order.confirmed.buyer", "order.shipped.buyer", "order.delivered.buyer",
            "order.cancelled.buyer", "order.cancelled.seller", "order.completed.seller", "order.refunded.buyer",
            "order.refunded.seller", "order.expired.buyer", "order.expired.seller", "order.autocompleted.seller",
            "return.opened.seller", "return.arrived.buyer", "return.refunded.buyer",
            "return.denied.buyer", "dispute.opened.seller", "dispute.held", "dispute.contested.buyer",
            "dispute.escalated.buyer", "dispute.escalated.seller", "dispute.message", "dispute.seller_refunded.buyer",
            "dispute.withdrawn", "dispute.refunded.buyer", "dispute.refunded.seller", "dispute.seller_paid.buyer",
            "dispute.seller_paid.seller", "dispute.split.buyer", "dispute.split.seller", "listing.approved", "listing.rejected", "listing.needs_changes", "account.strike",
            "account.suspended", "account.banned", "account.reinstated", "chat.message");

    public List<Outgoing> route(OrderStatusChanged e) {
        List<Outgoing> out = new ArrayList<>();
        String to = e.to();
        if ("DISPUTED".equals(e.from()) || "DISPUTED".equals(to)) {
            return out; // DisputeChanged tells it, and a withdrawn dispute isn't a second delivery (PLAN.md 9.2)
        }
        if ("SYSTEM".equals(e.actorRole()) && "CANCELLED".equals(to)) { // the seller didn't confirm in time (PLAN 10.3)
            add(out, e.buyerId(), e.actorId(), ENotificationType.ORDER_UPDATE, "order.expired.buyer",
                    List.of(e.orderNumber()), BUYER_ORDERS);
            add(out, e.sellerId(), e.actorId(), ENotificationType.ORDER_UPDATE, "order.expired.seller",
                    List.of(e.orderNumber()), SELLER_ORDERS);
            return out;
        }
        if ("SYSTEM".equals(e.actorRole()) && "COMPLETED".equals(to)) { // the return window closed, nobody clicked
            add(out, e.sellerId(), e.actorId(), ENotificationType.ORDER_UPDATE, "order.autocompleted.seller",
                    List.of(e.orderNumber()), SELLER_ORDERS);
            return out;
        }
        if (BUYER_HEARS.contains(to)) {
            add(out, e.buyerId(), e.actorId(), ENotificationType.ORDER_UPDATE, "order." + key(to) + ".buyer",
                    List.of(e.orderNumber()), BUYER_ORDERS);
        }
        if (SELLER_HEARS.contains(to) && !(e.from() != null && "PENDING".equals(to))) {
            add(out, e.sellerId(), e.actorId(), ENotificationType.ORDER_UPDATE, "order." + key(to) + ".seller",
                    List.of(e.orderNumber()), SELLER_ORDERS);
        }
        // An order without a buyer account (manual sale) concerns only the seller who recorded it
        if (e.buyerId() == null) {
            out.clear();
        }
        return out;
    }

    public List<Outgoing> route(ReturnStatusChanged e) {
        List<Outgoing> out = new ArrayList<>();
        if (e.from() == null) {
            add(out, e.sellerId(), e.actorId(), ENotificationType.RETURN_UPDATE, "return.opened.seller",
                    List.of(e.orderNumber()), SELLER_ORDERS);
        } else if (RETURN_BUYER_HEARS.contains(e.to())) {
            add(out, e.buyerId(), e.actorId(), ENotificationType.RETURN_UPDATE, "return." + key(e.to()) + ".buyer",
                    List.of(e.orderNumber()), BUYER_ORDERS);
        }
        return out;
    }

    /** The dispute's page is the same for both sides. */
    public List<Outgoing> route(DisputeChanged e) {
        List<Outgoing> out = new ArrayList<>();
        String money = e.refundCents() == null ? null : com.wovely.common.money.Money.ofCents(e.refundCents()).toString();
        switch (e.kind()) {
            case OPENED -> tell(out, e, e.sellerId(), "dispute.opened.seller", e.respondBy() == null ? null : DEADLINE.format(e.respondBy()));
            case HELD -> both(out, e, "dispute.held", "dispute.held", null);
            case CONTESTED -> tell(out, e, e.buyerId(), "dispute.contested.buyer", null);
            case ESCALATED -> both(out, e, "dispute.escalated.buyer", "dispute.escalated.seller", null);
            case MESSAGE -> both(out, e, "dispute.message", "dispute.message", null);
            case SELLER_REFUNDED -> tell(out, e, e.buyerId(), "dispute.seller_refunded.buyer", money);
            case WITHDRAWN -> both(out, e, "dispute.withdrawn", "dispute.withdrawn", null);
            case DECIDED -> both(out, e, "dispute." + key(e.state()) + ".buyer", "dispute." + key(e.state()) + ".seller", money);
        }
        return out;
    }

    private static void both(List<Outgoing> out, DisputeChanged e, String buyerText, String sellerText, String detail) {
        tell(out, e, e.buyerId(), buyerText, detail);
        tell(out, e, e.sellerId(), sellerText, detail);
    }

    private static void tell(List<Outgoing> out, DisputeChanged e, String recipient, String template, String detail) {
        add(out, recipient, e.actorId(), ENotificationType.DISPUTE_UPDATE, template,
                detail == null ? List.of(e.orderNumber()) : List.of(e.orderNumber(), detail), "/orders/" + e.orderId() + "/dispute");
    }

    public List<Outgoing> route(ListingModerated e) {
        return List.of(new Outgoing(e.sellerId(), ENotificationType.LISTING_MODERATION, "listing." + key(e.status()),
                List.of(e.productName(), Objects.requireNonNullElse(e.reason(), "")), "/seller/inventory"));
    }

    public List<Outgoing> route(PenaltyApplied e) {
        String template = "STRIKE".equals(e.action()) ? "account.strike"
                : "ACTIVE".equals(e.accountStatus()) ? "account.reinstated" : "account." + key(e.accountStatus());
        String until = e.suspendedUntil() == null ? "" : e.suspendedUntil().toString().substring(0, 10);
        return List.of(new Outgoing(e.userId(), ENotificationType.ACCOUNT, template,
                List.of(String.valueOf(e.strikes()), until), "/settings"));
    }

    public List<Outgoing> route(MessageSent e) {
        if (Objects.equals(e.senderId(), e.receiverId())) {
            return List.of();
        }
        return List.of(new Outgoing(e.receiverId(), ENotificationType.CHAT, "chat.message",
                List.of(e.senderName(), e.preview()), "/messages"));
    }

    private static void add(List<Outgoing> out, String recipient, String actorId, ENotificationType type,
            String template, List<String> args, String link) {
        if (recipient != null && !recipient.equals(actorId)) {
            out.add(new Outgoing(recipient, type, template, args, link));
        }
    }

    private static String key(String status) {
        return status.toLowerCase(Locale.ROOT);
    }
}
