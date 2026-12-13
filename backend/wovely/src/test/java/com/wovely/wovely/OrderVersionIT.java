package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import com.wovely.wovely.config.OrderVersionBackfill;
import com.wovely.wovely.messaging.CoreOutboxRelay;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.repository.UserRepository;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.Orders;
import com.wovely.wovely.support.TestTokens;

/** PLAN.md 8.4 — two changes to one order at the same time: one wins, the other is told, nothing is overwritten. */
class OrderVersionIT extends AbstractMongoIT {

    @Autowired MockMvc mvc;
    @MockitoSpyBean OrderRepository orders;
    @Autowired UserRepository users;
    @Autowired MongoTemplate mongo;
    @Autowired OrderVersionBackfill backfill;
    @Autowired CoreOutboxRelay relay;

    private Order order(EOrderStatus status) {
        Order o = Orders.order(null, users.findByUsername("testuser").orElseThrow().getId(),
                users.findByUsername("seller").orElseThrow().getId(), status);
        o.setOrderNumber("ORD-" + UUID.randomUUID());
        return o;
    }

    private long copies(Order o) {
        return mongo.getCollection("orders").countDocuments(new Document("order_number", o.getOrderNumber()));
    }

    @Test
    void theSecondOfTwoStaleSavesIsRefused() {
        String id = orders.save(order(EOrderStatus.PENDING)).getId();
        Order seller = orders.findById(id).orElseThrow();
        Order buyer = orders.findById(id).orElseThrow();
        buyer.setStatus(EOrderStatus.CANCELLED);
        orders.save(buyer);
        seller.setStatus(EOrderStatus.CONFIRMED);
        assertThatThrownBy(() -> orders.save(seller)).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(orders.findById(id).orElseThrow().getStatus()).isEqualTo(EOrderStatus.CANCELLED);
    }

    /** Spring Data takes a missing version for a new document: without the backfill, saving an old order would fail. */
    @Test
    void ordersFromBeforeTheVersionCanStillBeChanged() {
        Order old = orders.save(order(EOrderStatus.PENDING));
        mongo.getCollection("orders").updateOne(new Document("_id", new ObjectId(old.getId())),
                new Document("$unset", new Document("version", "")));

        assertThat(backfill.backfill()).isGreaterThanOrEqualTo(1);
        assertThat(backfill.backfill()).isZero();

        Order loaded = orders.findById(old.getId()).orElseThrow();
        loaded.setStatus(EOrderStatus.CONFIRMED);
        orders.save(loaded);
        assertThat(copies(old)).isEqualTo(1);
        assertThat(orders.findById(old.getId()).orElseThrow().getStatus()).isEqualTo(EOrderStatus.CONFIRMED);
    }

    /** The relay removes sent events all the time; that must not look like a competing change. */
    @Test
    void sendingEventsDoesNotDisturbAChangeInProgress() {
        Order o = order(EOrderStatus.PENDING);
        o.recordStatusChange(new com.wovely.wovely.models.OrderStatusChange(null, EOrderStatus.PENDING, new java.util.Date(),
                "BUYER", o.getBuyerId(), null));
        o = orders.save(o);
        Order loaded = orders.findById(o.getId()).orElseThrow();
        relay.publishPending();
        loaded.setAdminNotes("checked");
        orders.save(loaded);
        assertThat(orders.findById(o.getId()).orElseThrow().getAdminNotes()).isEqualTo("checked");
    }

    @Test
    void thePersonWhoLosesTheRaceGets409() throws Exception {
        Order o = orders.save(order(EOrderStatus.PENDING));
        org.mockito.Mockito.doAnswer(inv -> { // somebody else saves between this request's read and its write
            Order read = mongo.findById(o.getId(), Order.class);
            mongo.getCollection("orders").updateOne(new Document("_id", new ObjectId(o.getId())),
                    new Document("$inc", new Document("version", 1L)));
            return java.util.Optional.of(read);
        }).when(orders).findById(o.getId());

        mvc.perform(post("/api/orders/" + o.getId() + "/cancel")
                .header("Authorization", TestTokens.bearer(TestTokens.buyer())))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("This order just changed. Reload and try again"));
    }

    @Test
    void theVersionIsNotPartOfTheApi() {
        assertThat(tools.jackson.databind.json.JsonMapper.builder().build()
                .writeValueAsString(order(EOrderStatus.PENDING))).doesNotContain("\"version\"");
    }
}
