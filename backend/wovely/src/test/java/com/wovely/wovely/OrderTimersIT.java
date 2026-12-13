package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.EReturnStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.repository.OrderTimerStore;
import com.wovely.wovely.repository.ReturnRequestRepository;
import com.wovely.wovely.services.OrderTimerService;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.FakePayments;
import com.wovely.wovely.support.Orders;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;

/**
 * PLAN.md 10.3 — the order timers against a real MongoDB, with a second instance of the application on the same
 * database: a job runs on one instance at a time and every order is settled exactly once.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OrderTimersIT extends AbstractMongoIT {

    @Autowired OrderTimerService timers;
    @MockitoSpyBean OrderTimerStore store;
    @MockitoSpyBean OrderRepository orders;
    @Autowired ReturnRequestRepository returns;
    @Autowired FakePayments payments;
    @Autowired MongoTemplate mongo;

    ConfigurableApplicationContext secondInstance;

    @BeforeAll
    void startSecondInstance() {
        secondInstance = new SpringApplicationBuilder(WovelyApplication.class).profiles("test").run(
                "--server.port=0",
                "--spring.mongodb.uri=" + MONGO.getConnectionString() + "/" + mongo.getDb().getName(),
                "--spring.rabbitmq.host=" + RABBIT.getHost(),
                "--spring.rabbitmq.port=" + RABBIT.getAmqpPort(),
                "--spring.rabbitmq.username=" + RABBIT.getAdminUsername(),
                "--spring.rabbitmq.password=" + RABBIT.getAdminPassword());
    }

    @AfterAll
    void stopSecondInstance() {
        if (secondInstance != null) {
            secondInstance.close();
        }
    }

    private static Date ago(Duration d) {
        return Date.from(Instant.now().minus(d));
    }

    /** A wallet-paid order (20.00 RON) of its own buyer, seller and product. */
    private static Order paid(EOrderStatus status, Duration createdAgo) {
        String unique = UUID.randomUUID().toString();
        Order o = Orders.order(null, "b-" + unique, "s-" + unique, status);
        o.setOrderNumber("ORD-" + unique);
        o.getItems()[0].setProductId("p-" + unique);
        o.setCreatedAt(ago(createdAgo));
        return o;
    }

    private Order delivered(Duration deliveredAgo) {
        Order o = paid(EOrderStatus.DELIVERED, deliveredAgo.plusDays(3));
        o.setDeliveredAt(ago(deliveredAgo));
        return save(o);
    }

    private Order reload(Order o) {
        return orders.findById(o.getId()).orElseThrow();
    }

    /** Stores the order and its payment, as a checkout would have. */
    private Order save(Order o) {
        Order saved = orders.save(o);
        payments.paid(saved.getId(), saved.getBuyerId(), saved.getSellerId(), 2000);
        return saved;
    }

    /** Instructions travel over RabbitMQ: give them a moment, and then a moment more for an unwanted second one. */
    private static void soon(org.awaitility.core.ThrowingRunnable check) {
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(check);
    }

    private void assertCancelledOnce(Order o) {
        Order after = reload(o);
        assertThat(after.getStatus()).isEqualTo(EOrderStatus.CANCELLED);
        assertThat(after.getStatusHistory()).filteredOn(c -> c.to() == EOrderStatus.CANCELLED).singleElement()
                .satisfies(c -> {
                    assertThat(c.actorRole()).isEqualTo("SYSTEM");
                    assertThat(c.actorId()).isEqualTo("system");
                });
        soon(() -> {
            assertThat(payments.balance(o.getBuyerId())).isEqualTo(2000);
            assertThat(payments.stockReleases("cancel:" + o.getId())).isNotEmpty();
        });
    }

    @Test
    void unconfirmedOrderIsCancelledRefundedAndRestockedAfter48Hours() {
        Order stale = save(paid(EOrderStatus.PENDING, Duration.ofHours(49)));
        Order recent = save(paid(EOrderStatus.PENDING, Duration.ofHours(47)));
        Order confirmed = save(paid(EOrderStatus.CONFIRMED, Duration.ofDays(9)));

        timers.cancelUnconfirmed();

        assertCancelledOnce(stale);
        assertThat(reload(recent).getStatus()).isEqualTo(EOrderStatus.PENDING);
        assertThat(reload(confirmed).getStatus()).isEqualTo(EOrderStatus.CONFIRMED);
    }

    @Test
    void anOrderPutBackToPendingGetsAFresh48Hours() {
        Order o = paid(EOrderStatus.PENDING, Duration.ofDays(5));
        o.setStatusHistory(List.of(
                new OrderStatusChange(null, EOrderStatus.PENDING, o.getCreatedAt(), "BUYER", o.getBuyerId(), null),
                new OrderStatusChange(EOrderStatus.CONFIRMED, EOrderStatus.PENDING, ago(Duration.ofHours(1)), "ADMIN",
                        "admin-1", null)));
        orders.save(o);

        timers.cancelUnconfirmed();

        assertThat(reload(o).getStatus()).isEqualTo(EOrderStatus.PENDING);
    }

    @Test
    void deliveredOrderPaysTheSellerWhenTheReturnWindowCloses() {
        Order due = delivered(Duration.ofDays(31));
        Order inWindow = delivered(Duration.ofDays(29));
        Order legacy = save(paid(EOrderStatus.DELIVERED, Duration.ofDays(40))); // no deliveredAt: createdAt counts

        timers.completeDelivered();

        assertThat(reload(due).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
        soon(() -> assertThat(payments.balance(due.getSellerId())).isEqualTo(2000));
        assertThat(reload(inWindow).getStatus()).isEqualTo(EOrderStatus.DELIVERED);
        assertThat(payments.balance(inWindow.getSellerId())).isZero();
        assertThat(reload(legacy).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
    }

    @Test
    void openReturnsAndDisputesHoldThePayoutUntilTheyAreClosed() {
        Order returning = delivered(Duration.ofDays(31));
        ReturnRequest ret = new ReturnRequest();
        ret.setOrderId(returning.getId());
        ret.setStatus(EReturnStatus.INSPECTION.name());
        ret = returns.save(ret);
        Order disputed = delivered(Duration.ofDays(31));
        disputed.setStatus(EOrderStatus.DISPUTED);
        orders.save(disputed);

        timers.completeDelivered();
        assertThat(reload(returning).getStatus()).isEqualTo(EOrderStatus.DELIVERED);
        assertThat(reload(disputed).getStatus()).isEqualTo(EOrderStatus.DISPUTED);

        ret.setStatus(EReturnStatus.DENIED.name());
        returns.save(ret);
        timers.completeDelivered();
        assertThat(reload(returning).getStatus()).isEqualTo(EOrderStatus.COMPLETED);
        soon(() -> assertThat(payments.balance(returning.getSellerId())).isEqualTo(2000));
        assertThat(reload(disputed).getStatus()).isEqualTo(EOrderStatus.DISPUTED);
    }

    @Test
    void aJobHeldByAnotherInstanceDoesNotRunHere() {
        Order stale = save(paid(EOrderStatus.PENDING, Duration.ofHours(49)));
        var held = secondInstance.getBean(LockProvider.class).lock(new LockConfiguration(Instant.now(),
                OrderTimerService.CANCEL_LOCK, Duration.ofMinutes(5), Duration.ZERO)).orElseThrow();
        try {
            timers.cancelUnconfirmed();
            assertThat(reload(stale).getStatus()).isEqualTo(EOrderStatus.PENDING);
        } finally {
            held.unlock();
        }
        timers.cancelUnconfirmed();
        assertCancelledOnce(stale);
    }

    @Test
    void twoInstancesRunningTogetherSettleEachOrderOnce() throws Exception {
        List<Order> stale = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            stale.add(save(paid(EOrderStatus.PENDING, Duration.ofHours(49))));
        }
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> runs = new ArrayList<>();
            for (OrderTimerService instance : List.of(timers, secondInstance.getBean(OrderTimerService.class))) {
                runs.add(pool.submit(() -> {
                    start.await();
                    instance.cancelUnconfirmed();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> run : runs) {
                run.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(stale).allSatisfy(this::assertCancelledOnce);
    }

    /** PLAN.md 8.4: a failed run changed nothing, so the order is simply still due. Before, a person had to settle it. */
    @Test
    void anOrderThatFailedIsSettledByTheNextRun() {
        Order stale = save(paid(EOrderStatus.PENDING, Duration.ofHours(49)));
        doThrow(new DataAccessResourceFailureException("mongo away")).when(orders)
                .save(argThat((Order o) -> o != null && stale.getId().equals(o.getId())));
        timers.cancelUnconfirmed();
        assertThat(reload(stale).getStatus()).isEqualTo(EOrderStatus.PENDING);
        assertThat(payments.balance(stale.getBuyerId())).isZero();
        reset(orders);
        timers.cancelUnconfirmed();
        assertCancelledOnce(stale);
    }

    /** Orders that were left claimed by a run that died, from before claims were dropped. */
    @Test
    void ordersStuckWithAnOldClaimAreSettledToo() {
        Order stuck = save(paid(EOrderStatus.PENDING, Duration.ofHours(49)));
        mongo.getCollection("orders").updateOne(new org.bson.Document("_id", new org.bson.types.ObjectId(stuck.getId())),
                new org.bson.Document("$set", new org.bson.Document("timerClaimedAt", ago(Duration.ofHours(3)))));
        timers.cancelUnconfirmed();
        assertCancelledOnce(stuck);
    }

    /** The job's lock ran out while it was slow and a second run starts: the order's version decides. */
    @Test
    void twoRunsOnTheSameOrderSettleItOnce() {
        Order stale = save(paid(EOrderStatus.PENDING, Duration.ofHours(49)));
        Order slow = reload(stale);
        timers.cancelUnconfirmed();
        doReturn(List.of(stale.getId())).when(store).findDue(eq(EOrderStatus.PENDING), any());
        doReturn(Optional.of(slow)).when(store).stillDue(eq(stale.getId()), any(), any());
        timers.cancelUnconfirmed(); // works on what it read before the first run
        assertCancelledOnce(stale);
    }
}
