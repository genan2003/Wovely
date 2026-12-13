package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.config.DisputeBackfill;
import com.wovely.wovely.models.Dispute;
import com.wovely.wovely.models.EAccountStatus;
import com.wovely.wovely.models.EDeliveryOption;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.payload.request.CreateReturnRequest;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.repository.ReturnRequestRepository;
import com.wovely.wovely.security.services.UserDetailsImpl;
import com.wovely.wovely.services.DisputeService;
import com.wovely.wovely.services.OrderService;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;
import com.wovely.wovely.services.OrderTimerService;
import com.wovely.wovely.services.ReturnService;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;
import com.wovely.wovely.support.Orders;

/** PLAN.md 9.2 — a dispute freezes the order, always ends, and the money ends where the decision says. */
class DisputeIT extends AbstractMongoIT {

    @Autowired DisputeService disputes;
    @Autowired OrderService orderService;
    @Autowired ReturnService returnService;
    @Autowired OrderTimerService timers;
    @Autowired DisputeBackfill backfill;
    @Autowired OrderRepository orders;
    @Autowired ReturnRequestRepository returns;
    @Autowired FakePayments payments;
    @Autowired MongoTemplate mongo;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.wovely.wovely.messaging.CoreOutboxRelay relay;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();
    private final String admin = "a-" + UUID.randomUUID();

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private void as(String id, String role) {
        var user = new UserDetailsImpl(id, id, id + "@x.ro", "pw", List.of(new SimpleGrantedAuthority(role)), EAccountStatus.ACTIVE, null);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }

    private void asBuyer() { as(buyer, "ROLE_USER"); }
    private void asSeller() { as(seller, "ROLE_SELLER"); }
    private void asAdmin() { as(admin, "ROLE_ADMIN"); }

    private static Date ago(Duration d) {
        return Date.from(Instant.now().minus(d));
    }

    /** p-1 × 2 @ 10.00, paid with 20.00 from the wallet. */
    private Order order(EOrderStatus status, Duration age) {
        Order o = Orders.order(null, buyer, seller, status);
        o.setOrderNumber("ORD-" + UUID.randomUUID());
        o.setDeliveryOption(EDeliveryOption.BICYCLE);
        o.setStatusHistory(List.of(new OrderStatusChange(EOrderStatus.PROCESSING, EOrderStatus.SHIPPED, ago(age.plusDays(1)), "SELLER", seller, null)));
        if (status != EOrderStatus.SHIPPED) {
            o.setDeliveredAt(ago(age));
        }
        o = orders.save(o);
        payments.paid(o.getId(), buyer, seller, 2000);
        return o;
    }

    private Order delivered() {
        return order(EOrderStatus.DELIVERED, Duration.ofDays(2));
    }

    private Order reload(Order o) {
        return orders.findById(o.getId()).orElseThrow();
    }

    private void open(Order o) {
        asBuyer();
        disputes.open(o.getId(), EDisputeReason.NOT_AS_DESCRIBED, "The colour is wrong", null);
    }

    private void contested(Order o) {
        open(o);
        asSeller();
        disputes.respond(o.getId(), false, "It is the colour in the photos", null);
        asAdmin();
    }

    private void awaitMoney(long toBuyer, long toSeller) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(payments.balance(buyer)).as("buyer").isEqualTo(toBuyer);
            assertThat(payments.balance(seller)).as("seller").isEqualTo(toSeller);
        });
    }

    private static void conflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(ApiException.class).extracting("status").hasToString("409 CONFLICT");
    }

    // ------------------------------------------------------------------ endings

    @Test
    void theSellerRefundsAtOnce() {
        Order o = delivered();
        open(o);
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.DISPUTED);
        asSeller();
        disputes.respond(o.getId(), true, null, null);
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.REFUNDED);
        assertThat(reload(o).getDispute().getState()).isEqualTo(EDisputeState.REFUNDED);
        assertThat(reload(o).getDispute().getRefundCents()).isEqualTo(2000);
        awaitMoney(2000, 0);
        assertThat(payments.stockReleases("cancel:" + o.getId())).as("the goods are with the buyer").isEmpty();
    }

    @Test
    void anAdminRefundsPaysOrSplits() {
        Order refund = delivered();
        contested(refund);
        disputes.decide(refund.getId(), EDisputeState.REFUNDED, null, "The photos differ");
        assertThat(reload(refund).getStatus()).isEqualTo(EOrderStatus.REFUNDED);
        awaitMoney(2000, 0);

        Order pay = delivered();
        contested(pay);
        disputes.decide(pay.getId(), EDisputeState.SELLER_PAID, null, "As shown in the listing");
        assertThat(reload(pay).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
        awaitMoney(2000, 2000);

        Order split = delivered();
        contested(split);
        disputes.decide(split.getId(), EDisputeState.SPLIT, 500L, "Partly right");
        Dispute d = reload(split).getDispute();
        assertThat(reload(split).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
        assertThat(d.getRefundCents()).isEqualTo(500);
        assertThat(d.getExplanation()).isEqualTo("Partly right");
        assertThat(d.getDecidedBy()).isEqualTo(admin);
        awaitMoney(2500, 3500);
    }

    @Test
    void afterThePayoutTheSellerGivesBack() {
        Order o = delivered();
        asBuyer();
        orderService.updateOrderStatus(o.getId(), EOrderStatus.COMPLETED, null, null, Actor.BUYER);
        awaitMoney(0, 2000);
        contested(o);
        disputes.decide(o.getId(), EDisputeState.SPLIT, 700L, "Partly right");
        awaitMoney(700, 1300);
    }

    @Test
    void aSplitStaysWithinWhatIsLeftAfterAReturn() {
        Order o = delivered();
        o.setRefundedCents(1500L);
        orders.save(o);
        contested(o);
        for (Long wrong : new Long[] { null, 0L, -1L, 500L, 2000L }) {
            assertThatThrownBy(() -> disputes.decide(o.getId(), EDisputeState.SPLIT, wrong, "x"))
                .as("%s of 500 left", wrong).isInstanceOf(ApiException.class).extracting("status").hasToString("400 BAD_REQUEST");
        }
        disputes.decide(o.getId(), EDisputeState.SPLIT, 499L, "x");
        assertThat(reload(o).getDispute().getRefundCents()).isEqualTo(499);
    }

    @Test
    void withdrawingRestoresTheOrderAndItCanBeOpenedAgain() {
        Order o = order(EOrderStatus.SHIPPED, Duration.ofDays(5));
        asBuyer();
        disputes.open(o.getId(), EDisputeReason.NOT_RECEIVED, "Nothing came", null);
        disputes.withdraw(o.getId());
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.SHIPPED);
        assertThat(reload(o).getDispute().getState()).isEqualTo(EDisputeState.WITHDRAWN);

        disputes.open(o.getId(), EDisputeReason.NOT_RECEIVED, "It was for the neighbour", null);
        Dispute again = reload(o).getDispute();
        assertThat(again.getState()).isEqualTo(EDisputeState.OPEN);
        assertThat(again.getMessages()).hasSize(2);
        assertThat(again.getRespondBy()).isAfter(ago(Duration.ofHours(-71)));
        assertThat(payments.balance(buyer)).isZero();
    }

    @Test
    void aDecisionIsFinal() {
        Order o = delivered();
        contested(o);
        disputes.decide(o.getId(), EDisputeState.SELLER_PAID, null, "x");
        conflict(() -> disputes.decide(o.getId(), EDisputeState.REFUNDED, null, "changed my mind"));
        conflict(() -> disputes.message(o.getId(), "one more thing", null));
        asBuyer();
        conflict(() -> disputes.open(o.getId(), EDisputeReason.NOT_AS_DESCRIBED, "again", null));
        conflict(() -> returnService.create(new CreateReturnRequest(o.getId(), List.of(new CreateReturnRequest.Item("p-1")), "x")));
        asSeller();
        conflict(() -> disputes.respond(o.getId(), true, null, null));
        awaitMoney(0, 2000);
    }

    // ------------------------------------------------------------------ while it is open

    @Test
    void nothingElseHappensToADisputedOrder() {
        Order o = delivered();
        open(o);
        conflict(() -> orderService.updateOrderStatus(o.getId(), EOrderStatus.COMPLETED, null, null, Actor.BUYER));
        conflict(() -> orderService.updateOrderStatus(o.getId(), EOrderStatus.DELIVERED, null, null, Actor.BUYER));
        conflict(() -> orderService.updateOrderStatus(o.getId(), EOrderStatus.CANCELLED, null, null, Actor.SELLER));
        conflict(() -> orderService.updateOrderStatus(o.getId(), EOrderStatus.REFUNDED, null, null, Actor.ADMIN));
        conflict(() -> returnService.create(new CreateReturnRequest(o.getId(), List.of(new CreateReturnRequest.Item("p-1")), "x")));
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())), new Update().set("deliveredAt", ago(Duration.ofDays(60))), Order.class);
        timers.completeDelivered();
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.DISPUTED);
        assertThat(payments.balance(seller)).isZero();
    }

    @Test
    void onlyTheRightPersonActs() {
        Order o = delivered();
        asSeller();
        assertThatThrownBy(() -> disputes.open(o.getId(), EDisputeReason.NOT_AS_DESCRIBED, "x", null)).extracting("status").hasToString("403 FORBIDDEN");
        open(o);
        assertThatThrownBy(() -> disputes.respond(o.getId(), true, null, null)).extracting("status").hasToString("403 FORBIDDEN");
        asSeller();
        assertThatThrownBy(() -> disputes.withdraw(o.getId())).extracting("status").hasToString("403 FORBIDDEN");
        asAdmin();
        conflict(() -> disputes.decide(o.getId(), EDisputeState.REFUNDED, null, "too early: the seller still has time"));
        conflict(() -> disputes.withdraw(o.getId()));
        as("stranger", "ROLE_USER");
        assertThatThrownBy(() -> disputes.get(o.getId())).extracting("status").hasToString("403 FORBIDDEN");
    }

    @Test
    void anAdminCanHoldAnOrderAndLetItGoAgain() {
        Order o = order(EOrderStatus.PROCESSING, Duration.ofDays(1));
        asAdmin();
        disputes.openAsAdmin(o.getId(), "Suspicious account");
        assertThat(reload(o).getDispute().getState()).isEqualTo(EDisputeState.UNDER_REVIEW);
        disputes.withdraw(o.getId());
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.PROCESSING);
    }

    @Test
    void twentyMessagesAtOnceAllArriveAndFiftyAreTheLimit() throws Exception {
        Order o = delivered();
        open(o);
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String text = "m" + i;
            calls.add(() -> { asBuyer(); return disputes.message(o.getId(), text, null); });
        }
        atOnce(calls);
        assertThat(reload(o).getDispute().getMessages()).hasSize(21);
        asBuyer();
        for (int i = 21; i < 50; i++) {
            disputes.message(o.getId(), "x", null);
        }
        conflict(() -> disputes.message(o.getId(), "51st", null));
    }

    /** Two admins, a withdrawal and a late agreement: exactly one of them counts, and only its money moves. */
    @Test
    void onlyOneEndingWins() throws Exception {
        for (int round = 0; round < 10; round++) {
            Order o = delivered();
            long b = payments.balance(buyer), s = payments.balance(seller);
            contested(o);
            List<Object> results = atOnce(List.of(
                    () -> { asAdmin(); return disputes.decide(o.getId(), EDisputeState.SELLER_PAID, null, "x"); },
                    () -> { asAdmin(); return disputes.decide(o.getId(), EDisputeState.SPLIT, 500L, "x"); },
                    () -> { asSeller(); return disputes.respond(o.getId(), true, null, null); }));
            assertThat(results).filteredOn(r -> r != null).hasSize(1);
            EDisputeState end = reload(o).getDispute().getState();
            long toBuyer = end == EDisputeState.REFUNDED ? 2000 : end == EDisputeState.SPLIT ? 500 : 0;
            awaitMoney(b + toBuyer, s + 2000 - toBuyer);
        }
    }

    /** Runs all at once; null for a call that was refused or lost the race. */
    private static List<Object> atOnce(List<Callable<Object>> calls) throws Exception {
        var pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> all = calls.stream().map(c -> pool.submit(() -> {
                go.await();
                try {
                    return c.call();
                } catch (ApiException | OptimisticLockingFailureException lost) {
                    return null;
                } finally {
                    SecurityContextHolder.clearContext();
                }
            })).toList();
            go.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> f : all) {
                results.add(f.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ time

    @Test
    void aSilentSellerIsPassedOnToAnAdminNotRefunded() {
        Order late = delivered();
        open(late);
        Order inTime = delivered();
        open(inTime);
        mongo.updateFirst(new Query(Criteria.where("_id").is(late.getId())), new Update().set("dispute.respondBy", ago(Duration.ofMinutes(1))), Order.class);
        SecurityContextHolder.clearContext();

        disputes.escalateOverdue();
        disputes.escalateOverdue();

        assertThat(reload(late).getDispute().getState()).isEqualTo(EDisputeState.UNDER_REVIEW);
        assertThat(reload(late).getDispute().isSellerSilent()).isTrue();
        assertThat(reload(late).getStatus()).isEqualTo(EOrderStatus.DISPUTED);
        assertThat(reload(inTime).getDispute().getState()).isEqualTo(EDisputeState.OPEN);
        assertThat(payments.balance(buyer)).isZero();
    }

    @Test
    void theTimerWaitsWhileADeniedReturnCanStillBeAppealed() {
        Order o = order(EOrderStatus.DELIVERED, Duration.ofDays(36));
        ReturnRequest r = new ReturnRequest();
        r.setOrderId(o.getId());
        r.setBuyerId(buyer);
        r.setSellerId(seller);
        r.setItems(List.of(o.getItems()[0]));
        r.setStatus("INSPECTION");
        r = returns.save(r);
        asSeller();
        returnService.updateStatus(r.getId(), "DENIED");
        assertThat(returns.findById(r.getId()).orElseThrow().getDecidedAt()).isNotNull();

        timers.completeDelivered();
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.DELIVERED);
        asBuyer();
        disputes.open(o.getId(), EDisputeReason.RETURN_DENIED, "It really is broken", null);
        disputes.withdraw(o.getId());

        mongo.updateFirst(new Query(Criteria.where("_id").is(r.getId())), new Update().set("decidedAt", ago(Duration.ofDays(8))), ReturnRequest.class);
        timers.completeDelivered();
        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
    }

    // ------------------------------------------------------------------ orders disputed before this existed

    @Test
    void oldDisputedOrdersGetADisputeThatCanBeDecided() {
        Order o = delivered();
        mongo.getCollection("orders").updateOne(new Document("_id", new ObjectId(o.getId())), new Document("$set",
                new Document("status", "DISPUTED").append("is_disputed", true).append("dispute_reason", "Parcel damaged")
                    .append("status_history", List.of(new Document("from", "DELIVERED").append("to", "DISPUTED").append("at", ago(Duration.ofHours(5)))
                        .append("actorRole", "ADMIN").append("actorId", admin)))));
        assertThat(backfill.backfill()).isGreaterThanOrEqualTo(1);
        assertThat(backfill.backfill()).isZero();

        Dispute d = reload(o).getDispute();
        assertThat(d.getState()).isEqualTo(EDisputeState.UNDER_REVIEW);
        assertThat(d.getPreviousStatus()).isEqualTo(EOrderStatus.DELIVERED);
        assertThat(d.getMessages()).singleElement().satisfies(m -> assertThat(m.text()).isEqualTo("Parcel damaged"));
        asAdmin();
        disputes.decide(o.getId(), EDisputeState.REFUNDED, null, "Damaged");
        awaitMoney(2000, 0);
    }

    // ------------------------------------------------------------------ news (step 3)

    /** Holds the relay's work back by looking at what each save stored: the order is read before it is published. */
    private List<String> news(Order o, Runnable step) {
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())), new Update().set("outbox", List.of()), Order.class);
        List<String> seen = new ArrayList<>();
        doAnswer(i -> null).when(relay).publishPending();
        try {
            step.run();
            reload(o).getOutbox().stream().filter(e -> e.type().equals("DisputeChanged"))
                .map(e -> tools.jackson.databind.json.JsonMapper.builder().build().readTree(e.payload()))
                .forEach(e -> seen.add(e.path("kind").asString() + " " + e.path("state").asString() + " " + e.path("actorRole").asString()));
        } finally {
            org.mockito.Mockito.reset(relay);
        }
        return seen;
    }

    @Test
    void everyStepIsAnnouncedOnceWithTheSaveThatMadeIt() {
        Order o = delivered();
        assertThat(news(o, () -> open(o))).containsExactly("OPENED OPEN BUYER");
        assertThat(news(o, () -> { asSeller(); disputes.respond(o.getId(), false, "no", null); })).containsExactly("CONTESTED UNDER_REVIEW SELLER");
        assertThat(news(o, () -> { asAdmin(); disputes.decide(o.getId(), EDisputeState.SPLIT, 500L, "x"); })).containsExactly("DECIDED SPLIT ADMIN");

        Order r = delivered();
        news(r, () -> open(r));
        assertThat(news(r, () -> { asSeller(); disputes.respond(r.getId(), true, null, null); })).containsExactly("SELLER_REFUNDED REFUNDED SELLER");

        Order w = delivered();
        news(w, () -> open(w));
        assertThat(news(w, () -> disputes.withdraw(w.getId()))).containsExactly("WITHDRAWN WITHDRAWN BUYER");
        assertThat(news(w, () -> { asAdmin(); disputes.openAsAdmin(w.getId(), "x"); })).containsExactly("HELD UNDER_REVIEW ADMIN");

        Order late = delivered();
        news(late, () -> open(late));
        mongo.updateFirst(new Query(Criteria.where("_id").is(late.getId())), new Update().set("dispute.respondBy", ago(Duration.ofMinutes(1))), Order.class);
        assertThat(news(late, () -> { SecurityContextHolder.clearContext(); disputes.escalateOverdue(); })).containsExactly("ESCALATED UNDER_REVIEW SYSTEM");
    }

    /** Somebody writing ten messages in a row is one notice for the other side; an answer is news again. */
    @Test
    void messagesAreAnnouncedAtMostOnceAnHourPerAuthor() {
        Order o = delivered();
        news(o, () -> open(o));
        assertThat(news(o, () -> { disputes.message(o.getId(), "1", null); disputes.message(o.getId(), "2", null); })).containsExactly("MESSAGE OPEN BUYER");
        assertThat(news(o, () -> { asSeller(); disputes.message(o.getId(), "3", null); })).containsExactly("MESSAGE OPEN SELLER");
        assertThat(news(o, () -> { asBuyer(); disputes.message(o.getId(), "4", null); })).isEmpty();
        mongo.updateFirst(new Query(Criteria.where("_id").is(o.getId())), new Update().set("dispute.announced.BUYER", ago(Duration.ofMinutes(61))), Order.class);
        assertThat(news(o, () -> disputes.message(o.getId(), "5", null))).containsExactly("MESSAGE OPEN BUYER");
    }
}
