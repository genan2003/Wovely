package com.wovely.notifications.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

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

    private static final Set<String> BUYER_HEARS = Set.of("CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED", "REFUNDED");
    private static final Set<String> SELLER_HEARS = Set.of("PENDING", "CANCELLED", "COMPLETED", "REFUNDED");
    private static final Set<String> RETURN_BUYER_HEARS = Set.of("ARRIVED", "REFUNDED", "DENIED");

    /** Every text this router can ask for; each needs a title and a body in every language. */
    public static final List<String> TEMPLATE_KEYS = List.of(
            "order.pending.seller", "order.confirmed.buyer", "order.shipped.buyer", "order.delivered.buyer",
            "order.cancelled.buyer", "order.cancelled.seller", "order.completed.seller", "order.refunded.buyer",
            "order.refunded.seller", "return.opened.seller", "return.arrived.buyer", "return.refunded.buyer",
            "return.denied.buyer", "listing.approved", "listing.rejected", "listing.needs_changes", "account.strike",
            "account.suspended", "account.banned", "account.reinstated", "chat.message");

    public List<Outgoing> route(OrderStatusChanged e) {
        List<Outgoing> out = new ArrayList<>();
        String to = e.to();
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
