package com.wovely.notifications.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.wovely.common.events.DisputeChanged;
import com.wovely.common.events.DisputeChanged.Kind;
import com.wovely.common.events.ListingModerated;
import com.wovely.common.events.MessageSent;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.PenaltyApplied;
import com.wovely.common.events.ReturnStatusChanged;
import com.wovely.notifications.models.ENotificationType;

/** PLAN.md 8.3 — who hears about what. */
class NotificationRouterTest {

    static final Instant AT = Instant.parse("2026-12-01T10:00:00Z");
    final NotificationRouter router = new NotificationRouter();

    static OrderStatusChanged order(String from, String to, String actorRole, String actorId) {
        return new OrderStatusChanged("e-1", "o-1", "ORD-1", "buyer-1", "seller-1", from, to, actorRole, actorId, null,
                AT);
    }

    @ParameterizedTest(name = "{0} -> {1} by {2}: {4}")
    @CsvSource({
            // from,      to,         actorRole, actorId,   recipients (user:template ...)
            ",           PENDING,    BUYER,     buyer-1,   seller-1:order.pending.seller",
            "PENDING,    CONFIRMED,  SELLER,    seller-1,  buyer-1:order.confirmed.buyer",
            "PROCESSING, SHIPPED,    SELLER,    seller-1,  buyer-1:order.shipped.buyer",
            "SHIPPED,    DELIVERED,  SELLER,    seller-1,  buyer-1:order.delivered.buyer",
            "DELIVERED,  COMPLETED,  BUYER,     buyer-1,   seller-1:order.completed.seller",
            "PENDING,    CANCELLED,  BUYER,     buyer-1,   seller-1:order.cancelled.seller",
            "PENDING,    CANCELLED,  SELLER,    seller-1,  buyer-1:order.cancelled.buyer",
            "SHIPPED,    REFUNDED,   ADMIN,     admin-1,   buyer-1:order.refunded.buyer seller-1:order.refunded.seller",
            "CONFIRMED,  PROCESSING, SELLER,    seller-1,  ''",
            "DELIVERED,  COMPLETED,  SYSTEM,    system,    seller-1:order.autocompleted.seller",
            "PENDING,    CANCELLED,  SYSTEM,    system,    buyer-1:order.expired.buyer seller-1:order.expired.seller",
            "DELIVERED,  REFUNDED,   SYSTEM,    system,    buyer-1:order.refunded.buyer seller-1:order.refunded.seller",
    })
    void orderRecipients(String from, String to, String actorRole, String actorId, String expected) {
        List<Outgoing> out = router.route(order(from, to, actorRole, actorId));
        assertThat(out).extracting(o -> o.userId() + ":" + o.templateKey())
                .containsExactlyInAnyOrderElementsOf(expected.isBlank() ? List.of() : List.of(expected.split(" ")));
        assertThat(out).allSatisfy(o -> assertThat(o.type()).isEqualTo(ENotificationType.ORDER_UPDATE));
    }

    @Test
    void theActorIsNeverToldAboutTheirOwnChange() {
        // an admin cancelling on behalf of nobody else still tells both; a seller cancelling never tells the seller
        assertThat(router.route(order("PENDING", "CANCELLED", "SELLER", "seller-1")))
                .noneMatch(o -> o.userId().equals("seller-1"));
    }

    /** PLAN.md 9.2: the dispute has its own news; a withdrawn one would otherwise announce a second delivery. */
    @Test
    void anOrderEnteringOrLeavingADisputeIsNoOrderNews() {
        for (String other : List.of("SHIPPED", "DELIVERED", "COMPLETED", "REFUNDED")) {
            assertThat(router.route(order("DISPUTED", other, "ADMIN", "admin-1"))).as(other).isEmpty();
            assertThat(router.route(order(other, "DISPUTED", "BUYER", "buyer-1"))).as(other).isEmpty();
        }
    }

    private List<String> heard(DisputeChanged.Kind kind, String state, String role, String actorId, Long refundCents) {
        return router.route(new DisputeChanged("e-1", "o-1", "ORD-1", "buyer-1", "seller-1", kind, state, role, actorId,
                java.time.Instant.parse("2026-12-17T12:20:00Z"), refundCents, AT)).stream().map(o -> {
                    assertThat(o.type()).isEqualTo(ENotificationType.DISPUTE_UPDATE);
                    assertThat(o.link()).isEqualTo("/orders/o-1/dispute");
                    assertThat(o.args().get(0)).isEqualTo("ORD-1");
                    return o.userId() + " " + o.templateKey() + (o.args().size() > 1 ? " " + o.args().get(1) : "");
                }).toList();
    }

    @Test
    void whoHearsAboutADispute() {
        assertThat(heard(Kind.OPENED, "OPEN", "BUYER", "buyer-1", null)).containsExactly("seller-1 dispute.opened.seller 17.12.2026, 14:20");
        assertThat(heard(Kind.HELD, "UNDER_REVIEW", "ADMIN", "admin-1", null)).containsExactly("buyer-1 dispute.held", "seller-1 dispute.held");
        assertThat(heard(Kind.CONTESTED, "UNDER_REVIEW", "SELLER", "seller-1", null)).containsExactly("buyer-1 dispute.contested.buyer");
        assertThat(heard(Kind.ESCALATED, "UNDER_REVIEW", "SYSTEM", "system", null))
            .containsExactly("buyer-1 dispute.escalated.buyer", "seller-1 dispute.escalated.seller");
        assertThat(heard(Kind.MESSAGE, "OPEN", "BUYER", "buyer-1", null)).containsExactly("seller-1 dispute.message");
        assertThat(heard(Kind.MESSAGE, "OPEN", "SELLER", "seller-1", null)).containsExactly("buyer-1 dispute.message");
        assertThat(heard(Kind.MESSAGE, "OPEN", "ADMIN", "admin-1", null)).containsExactly("buyer-1 dispute.message", "seller-1 dispute.message");
        assertThat(heard(Kind.SELLER_REFUNDED, "REFUNDED", "SELLER", "seller-1", 3450L)).containsExactly("buyer-1 dispute.seller_refunded.buyer 34.50 RON");
        assertThat(heard(Kind.WITHDRAWN, "WITHDRAWN", "BUYER", "buyer-1", null)).containsExactly("seller-1 dispute.withdrawn");
        assertThat(heard(Kind.WITHDRAWN, "WITHDRAWN", "ADMIN", "admin-1", null)).containsExactly("buyer-1 dispute.withdrawn", "seller-1 dispute.withdrawn");
        assertThat(heard(Kind.DECIDED, "REFUNDED", "ADMIN", "admin-1", 3450L))
            .containsExactly("buyer-1 dispute.refunded.buyer 34.50 RON", "seller-1 dispute.refunded.seller 34.50 RON");
        assertThat(heard(Kind.DECIDED, "SELLER_PAID", "ADMIN", "admin-1", null)).containsExactly("buyer-1 dispute.seller_paid.buyer", "seller-1 dispute.seller_paid.seller");
        assertThat(heard(Kind.DECIDED, "SPLIT", "ADMIN", "admin-1", 500L))
            .containsExactly("buyer-1 dispute.split.buyer 5.00 RON", "seller-1 dispute.split.seller 5.00 RON");
    }

    @Test
    void manualSalesWithoutABuyerTellNobody() {
        var manual = new OrderStatusChanged("e-1", "o-1", "MAN-1", null, "seller-1", null, "COMPLETED", "SELLER",
                "seller-1", null, AT);
        assertThat(router.route(manual)).isEmpty();
    }

    @Test
    void orderLinksPointAtEachSidesOrderList() {
        Outgoing toBuyer = router.route(order("PROCESSING", "SHIPPED", "SELLER", "seller-1")).get(0);
        Outgoing toSeller = router.route(order(null, "PENDING", "BUYER", "buyer-1")).get(0);
        assertThat(toBuyer.link()).isEqualTo("/cart?tab=shipped");
        assertThat(toSeller.link()).isEqualTo("/seller/orders");
        assertThat(toBuyer.args()).containsExactly("ORD-1");
    }

    @ParameterizedTest(name = "{0} -> {1}: {2}")
    @CsvSource({
            ",          PICKED_UP,  seller-1:return.opened.seller",
            "PICKED_UP, ARRIVED,    buyer-1:return.arrived.buyer",
            "ARRIVED,   INSPECTION, ''",
            "INSPECTION,REFUNDED,   buyer-1:return.refunded.buyer",
            "PICKED_UP, DENIED,     buyer-1:return.denied.buyer",
    })
    void returnRecipients(String from, String to, String expected) {
        String actor = from == null ? "buyer-1" : "seller-1";
        var e = new ReturnStatusChanged("e-2", "r-1", "o-1", "ORD-1", "buyer-1", "seller-1", from, to, actor, AT);
        assertThat(router.route(e)).extracting(o -> o.userId() + ":" + o.templateKey())
                .containsExactlyInAnyOrderElementsOf(expected.isBlank() ? List.of() : List.of(expected.split(" ")));
    }

    @ParameterizedTest
    @CsvSource({ "APPROVED, listing.approved", "REJECTED, listing.rejected", "NEEDS_CHANGES, listing.needs_changes" })
    void moderationDecisionsGoToTheSeller(String status, String template) {
        var e = new ListingModerated("e-3", "p-1", "Wool scarf", "seller-1", status, "Blurry photo", AT);
        Outgoing o = router.route(e).get(0);
        assertThat(o.userId()).isEqualTo("seller-1");
        assertThat(o.type()).isEqualTo(ENotificationType.LISTING_MODERATION);
        assertThat(o.templateKey()).isEqualTo(template);
        assertThat(o.args()).containsExactly("Wool scarf", "Blurry photo");
        assertThat(o.link()).isEqualTo("/seller/inventory");
    }

    @ParameterizedTest
    @CsvSource({ "STRIKE, ACTIVE, account.strike", "STATUS, SUSPENDED, account.suspended",
            "STATUS, BANNED, account.banned", "STATUS, ACTIVE, account.reinstated" })
    void penaltiesGoToTheUserAsAccountNotices(String action, String status, String template) {
        var e = new PenaltyApplied("e-4", "u-1", action, status, 2, null, AT);
        Outgoing o = router.route(e).get(0);
        assertThat(o.userId()).isEqualTo("u-1");
        assertThat(o.type()).isEqualTo(ENotificationType.ACCOUNT);
        assertThat(o.templateKey()).isEqualTo(template);
    }

    @Test
    void aChatMessageGoesToTheReceiverWithAPreview() {
        var e = new MessageSent("e-5", "m-1", "buyer-1", "ana", "seller-1", "p-1", "Is it still available?", AT);
        Outgoing o = router.route(e).get(0);
        assertThat(o.userId()).isEqualTo("seller-1");
        assertThat(o.type()).isEqualTo(ENotificationType.CHAT);
        assertThat(o.templateKey()).isEqualTo("chat.message");
        assertThat(o.args()).containsExactly("ana", "Is it still available?");
        assertThat(o.link()).isEqualTo("/messages");
    }
}
