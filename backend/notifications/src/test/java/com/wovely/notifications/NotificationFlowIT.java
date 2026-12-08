package com.wovely.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.common.events.ListingModerated;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.notifications.messaging.NotificationEventsConfig;
import com.wovely.notifications.models.EChannel;
import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.NotificationPreferences;
import com.wovely.notifications.repository.NotificationRepository;
import com.wovely.notifications.repository.PreferencesRepository;
import com.wovely.notifications.support.AbstractNotificationsIT;
import com.wovely.notifications.support.TestTokens;

/** PLAN.md 8.3 end to end: RabbitMQ event → inbox + email (Mailpit), once, as the preferences allow. */
class NotificationFlowIT extends AbstractNotificationsIT {

    @Autowired RabbitTemplate rabbit;
    @Autowired NotificationRepository inbox;
    @Autowired PreferencesRepository preferences;
    @Autowired MockMvc mvc;

    private static String user() {
        String id = "it-" + UUID.randomUUID().toString().substring(0, 8);
        CONTACTS.put(id, id + "@wovely.test");
        return id;
    }

    private static OrderStatusChanged shipped(String eventId, String buyerId) {
        return new OrderStatusChanged(eventId, "o-" + eventId, "ORD-" + eventId.substring(0, 6), buyerId, "seller-it",
                "PROCESSING", "SHIPPED", "SELLER", "seller-it", null, Instant.now());
    }

    private void publish(OrderStatusChanged e) {
        rabbit.convertAndSend(OrderStatusChanged.EXCHANGE, OrderStatusChanged.ROUTING_KEY, e, m -> {
            m.getMessageProperties().setMessageId(e.eventId());
            return m;
        });
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private long inboxOf(String userId) {
        return inbox.countByUserIdAndReadFalse(userId);
    }

    @Test
    void anOrderShippedBecomesOneInboxEntryAndOneEmail() throws Exception {
        String buyer = user();
        String eventId = UUID.randomUUID().toString();

        publish(shipped(eventId, buyer));

        await("inbox entry", () -> inboxOf(buyer) == 1);
        await("email", () -> mailCount(buyer + "@wovely.test") == 1);
        assertThat(mailTo(buyer + "@wovely.test")).contains("a fost expediat"); // Romanian by default
        assertThat(inbox.findAll()).filteredOn(n -> n.getUserId().equals(buyer)).singleElement()
                .satisfies(n -> {
                    assertThat(n.getType()).isEqualTo(ENotificationType.ORDER_UPDATE);
                    assertThat(n.getLink()).isEqualTo("/cart?tab=shipped");
                });
    }

    @Test
    void theSameEventTwiceStillMeansOneEntryAndOneEmail() throws Exception {
        String buyer = user();
        String eventId = UUID.randomUUID().toString();

        publish(shipped(eventId, buyer));
        publish(shipped(eventId, buyer));
        await("first delivery", () -> mailCount(buyer + "@wovely.test") >= 1);
        Thread.sleep(1_500); // give the duplicate time to be (not) delivered

        assertThat(inboxOf(buyer)).isEqualTo(1);
        assertThat(mailCount(buyer + "@wovely.test")).isEqualTo(1);
    }

    @Test
    void optedOutOfEmailGetsTheInboxEntryOnly() throws Exception {
        String buyer = user();
        NotificationPreferences prefs = NotificationPreferences.defaults(buyer);
        prefs.getChannels().put(ENotificationType.ORDER_UPDATE, EnumSet.of(EChannel.IN_APP));
        preferences.save(prefs);

        publish(shipped(UUID.randomUUID().toString(), buyer));

        await("inbox entry", () -> inboxOf(buyer) == 1);
        Thread.sleep(1_000);
        assertThat(mailCount(buyer + "@wovely.test")).isZero();
    }

    @Test
    void optedOutOfEverythingGetsNothing() throws Exception {
        String buyer = user();
        NotificationPreferences prefs = NotificationPreferences.defaults(buyer);
        prefs.getChannels().put(ENotificationType.ORDER_UPDATE, EnumSet.noneOf(EChannel.class));
        preferences.save(prefs);
        String marker = user(); // a second event after it proves the first was processed
        publish(shipped(UUID.randomUUID().toString(), buyer));
        publish(shipped(UUID.randomUUID().toString(), marker));

        await("the later event", () -> inboxOf(marker) == 1);
        assertThat(inboxOf(buyer)).isZero();
        assertThat(mailCount(buyer + "@wovely.test")).isZero();
    }

    @Test
    void aModerationDecisionFromProductsReachesTheSellerInEnglishWhenAsked() throws Exception {
        String seller = user();
        NotificationPreferences prefs = NotificationPreferences.defaults(seller);
        prefs.setLanguage("en");
        preferences.save(prefs);
        var e = new ListingModerated(UUID.randomUUID().toString(), "p-1", "Linen apron", seller, "NEEDS_CHANGES",
                "Show the back", Instant.now());

        rabbit.convertAndSend(ListingModerated.EXCHANGE, ListingModerated.ROUTING_KEY, e);

        await("email", () -> mailCount(seller + "@wovely.test") == 1);
        assertThat(mailTo(seller + "@wovely.test")).contains("Linen apron").contains("needs changes");
    }

    @Test
    void aMalformedEventEndsInTheDeadLetterQueue() throws Exception {
        String dlq = NotificationEventsConfig.ORDER_QUEUE + ".dlq";
        rabbit.convertAndSend(OrderStatusChanged.EXCHANGE, OrderStatusChanged.ROUTING_KEY, java.util.Map.of("to", "SHIPPED"));

        Object[] dead = new Object[1];
        await("dead letter", () -> (dead[0] = rabbit.receive(dlq, 200)) != null);
    }

    @Test
    void theInboxApiShowsAndAcknowledgesOnlyTheCallersEntries() throws Exception {
        String buyer = user();
        publish(shipped(UUID.randomUUID().toString(), buyer));
        await("inbox entry", () -> inboxOf(buyer) == 1);
        String token = TestTokens.bearer(TestTokens.token(buyer, buyer, "ROLE_USER"));
        String id = inbox.findByUserIdOrderByCreatedAtDesc(buyer, org.springframework.data.domain.PageRequest.of(0, 1))
                .getContent().get(0).getId();

        mvc.perform(get("/api/notifications").header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.unread").value(1));
        mvc.perform(post("/api/notifications/" + id + "/read").header("Authorization", TestTokens.bearer(TestTokens.otherBuyer())))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/notifications/" + id + "/read").header("Authorization", token))
            .andExpect(status().isNoContent());
        mvc.perform(get("/api/notifications/unread-count").header("Authorization", token))
            .andExpect(jsonPath("$.count").value(0));
    }

    @Test
    void coreCanSendAPasswordResetLinkThatMailpitReceives() throws Exception {
        String user = user();
        mvc.perform(post("/internal/emails/account").header("X-Internal-Api-Key", "test-internal-key")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"" + user + "\",\"to\":\"" + user + "@wovely.test\",\"kind\":\"RESET_PASSWORD\",\"token\":\"tok-123\"}"))
            .andExpect(status().isAccepted());

        await("reset email", () -> mailCount(user + "@wovely.test") == 1);
        assertThat(mailTo(user + "@wovely.test")).contains("Alege o parol"); // Romanian by default
        assertThat(inboxOf(user)).as("account emails are not inbox entries").isZero();
    }
}
