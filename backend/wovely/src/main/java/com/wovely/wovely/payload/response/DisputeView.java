package com.wovely.wovely.payload.response;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.wovely.common.money.Money;
import com.wovely.wovely.models.Dispute;
import com.wovely.wovely.models.DisputeMessage;
import com.wovely.wovely.models.DisputePhoto;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;

/**
 * A dispute as one of its participants sees it. {@code actions} says what they can do now, so pages don't repeat the
 * rules. Who decided is not exposed, only that Wovely did.
 */
public record DisputeView(Actor viewer, String orderId, String orderNumber, String buyerName, String sellerName, EDisputeState state,
        EDisputeReason reason, String openedBy, Date openedAt, Date respondBy, boolean sellerSilent,
        List<Message> messages, Date decidedAt, BigDecimal refundAmount, Long refundCents, String explanation,
        BigDecimal refundableAmount, long refundableCents, List<String> actions) {

    public record Message(String author, String authorName, Date at, String text, List<DisputePhoto> photos) {
    }

    public static DisputeView of(Order o, Actor viewer, long refundableCents) {
        Dispute d = o.getDispute();
        List<Message> messages = d.getMessages().stream().map(m -> new Message(m.authorRole(), name(o, m), m.at(), m.text(), m.photos())).toList();
        return new DisputeView(viewer, o.getId(), o.getOrderNumber(), o.getBuyerName(), o.getSellerName(), d.getState(), d.getReason(),
                d.getOpenedBy(), d.getOpenedAt(), d.getRespondBy(), d.isSellerSilent(), messages, d.getDecidedAt(),
                Money.toDecimal(d.getRefundCents()), d.getRefundCents(), d.getExplanation(), Money.toDecimal(refundableCents),
                refundableCents, actions(d, viewer));
    }

    private static List<String> actions(Dispute d, Actor viewer) {
        List<String> can = new ArrayList<>();
        if (viewer == null || !d.isActive()) {
            return can;
        }
        can.add("MESSAGE");
        if (viewer.name().equals(d.getOpenedBy())) {
            can.add("WITHDRAW");
        }
        if (viewer == Actor.SELLER) {
            can.add("REFUND");
            if (d.getState() == EDisputeState.OPEN) {
                can.add("CONTEST");
            }
        }
        if (viewer == Actor.ADMIN && d.getState() == EDisputeState.UNDER_REVIEW) {
            can.add("DECIDE");
        }
        return can;
    }

    private static String name(Order o, DisputeMessage m) {
        return switch (m.authorRole()) {
            case "BUYER" -> o.getBuyerName();
            case "SELLER" -> o.getSellerName();
            default -> "Wovely";
        };
    }
}
