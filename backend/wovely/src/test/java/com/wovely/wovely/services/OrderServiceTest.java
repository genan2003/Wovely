package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;

import com.wovely.wovely.clients.CatalogClient;
import com.wovely.wovely.clients.CatalogClient.ProductSnapshot;
import com.wovely.common.error.ApiException;
import com.wovely.common.events.SettlementRequested;
import com.wovely.common.events.SettlementRequested.Action;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderItem;
import com.wovely.wovely.payload.request.CreateOrderRequest;
import com.wovely.wovely.payload.request.OrderInterventionRequest;
import com.wovely.wovely.payload.request.UpdateOrderRequest;
import com.wovely.wovely.payload.response.OrderDTO;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;
import com.wovely.wovely.support.Instructions;
import com.wovely.wovely.support.Orders;

/** PLAN.md 2.3 (interventions), 2.4 (transitions), 2.5 (edit reconciles stock). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderServiceTest {

    @Mock OrderRepository orderRepository;
    @Mock com.wovely.wovely.repository.ReturnRequestRepository returnRepository;
    @Mock CatalogClient catalogClient;
    @Mock com.wovely.wovely.clients.InventoryClient inventoryClient;
    @Mock AuditService auditService;
    @Mock EcoCarrierService ecoCarrierService;
    @Mock AddressService addressService;
    @Mock com.wovely.wovely.clients.PaymentsClient payments;
    @Mock OrderHoldService orderHolds;
    @Mock com.wovely.wovely.repository.UserRepository userRepository;
    final io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    @org.mockito.Spy CheckoutMetrics checkoutMetrics = new CheckoutMetrics(meters);
    @InjectMocks OrderService service;

    Order order;

    @BeforeEach
    void setUp() {
        order = Orders.order("o-1", "buyer-1", "seller-1", EOrderStatus.SHIPPED); // 1 item: p-1 × 2 @ 10.0
        when(orderRepository.findById("o-1")).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.insert(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        service.checkoutSaga = new com.wovely.wovely.checkout.CheckoutSaga(new com.wovely.wovely.checkout.InMemoryCheckoutStore(),
                inventoryClient, payments, orderRepository);
    }

    private static OrderInterventionRequest intervention(String action, EOrderStatus newStatus, String reason) {
        OrderInterventionRequest r = new OrderInterventionRequest();
        r.setAction(action);
        r.setNewStatus(newStatus);
        r.setReason(reason);
        return r;
    }

    private Order saved() {
        ArgumentCaptor<Order> c = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository, times(1)).save(c.capture());
        return c.getValue();
    }

    // ---------------------------------------------------------------- 2.3 interventions

    /** PLAN.md 9.2: a disputed order is decided, not edited around; the dispute itself is in DisputeIT. */
    @Test
    void noInterventionOnADisputedOrder() {
        order.setStatus(EOrderStatus.DISPUTED);
        for (String action : List.of("UPDATE_STATUS", "FORCE_REFUND", "CANCEL_ORDER", "UPDATE_TRACKING")) {
            assertThatThrownBy(() -> service.applyIntervention("o-1", intervention(action, EOrderStatus.DELIVERED, "x")))
                .as(action).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        }
        verify(orderRepository, never()).save(any());
    }

    @Test
    void unknownActionIsBadRequest() {
        assertThatThrownBy(() -> service.applyIntervention("o-1", intervention("TELEPORT", null, null)))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void forceRefundAfterShippingDoesNotRestock() {
        service.applyIntervention("o-1", intervention("FORCE_REFUND", null, "Lost parcel"));
        Order s = saved();
        assertThat(s.getStatus()).isEqualTo(EOrderStatus.REFUNDED);
        assertThat(Instructions.stock(s)).isEmpty();
        assertThat(Instructions.money(s)).extracting(SettlementRequested::action).containsExactly(Action.REFUND_ALL);
    }

    @Test
    void forceRefundBeforeShippingRestocks() {
        order.setStatus(EOrderStatus.PROCESSING);
        service.applyIntervention("o-1", intervention("FORCE_REFUND", null, "Seller unavailable"));
        assertRestocks(saved(), "cancel:o-1");
    }

    private static void assertRestocks(Order o, String operation) {
        assertThat(Instructions.stock(o)).singleElement().satisfies(r -> {
            assertThat(r.operationId()).isEqualTo(operation);
            assertThat(r.sellerId()).isEqualTo("seller-1");
            assertThat(r.lines()).containsExactly(new com.wovely.common.events.StockReleaseRequested.Line("p-1", 2));
        });
    }

    @Test
    void adminCannotReopenCancelledOrder() {
        order.setStatus(EOrderStatus.CANCELLED);
        assertThatThrownBy(() -> service.applyIntervention("o-1", intervention("UPDATE_STATUS", EOrderStatus.PENDING, null)))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void interventionIsAuditedExactlyOnce() {
        service.applyIntervention("o-1", intervention("UPDATE_STATUS", EOrderStatus.DELIVERED, "carrier confirmed"));
        verify(auditService, times(1)).record(anyString(), anyString(), anyString());
    }

    // ---------------------------------------------------------------- 2.4 transitions via buyer/seller

    @Test
    void buyerCannotConfirmReceiptBeforeShipping() {
        order.setStatus(EOrderStatus.PENDING);
        assertThatThrownBy(() -> service.updateOrderStatus("o-1", EOrderStatus.DELIVERED, null, null, Actor.BUYER))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void repeatingTheCurrentStatusIsANoOp() {
        order.setStatus(EOrderStatus.CANCELLED);
        OrderDTO dto = service.updateOrderStatus("o-1", EOrderStatus.CANCELLED, "again", null, Actor.BUYER);
        assertThat(dto.getStatus()).isEqualTo(EOrderStatus.CANCELLED);
        verify(orderRepository, never()).save(any());
        assertThat(order.getOutbox()).isEmpty();
    }

    @Test
    void sameStatusWithNewEtaOnlyUpdatesEta() {
        order.setStatus(EOrderStatus.PROCESSING);
        service.updateOrderStatus("o-1", EOrderStatus.PROCESSING, null, 4, Actor.SELLER);
        assertThat(saved().getEstimatedDeliveryDays()).isEqualTo(4);
    }

    // ---------------------------------------------------------------- 2.5 edit reconciles stock

    private static UpdateOrderRequest items(CreateOrderRequest.Item... items) {
        UpdateOrderRequest r = new UpdateOrderRequest();
        r.setItems(List.of(items));
        return r;
    }

    @Test
    void increasingQuantityDeductsOnlyTheDeltaAndRecomputesTotal() {
        order.setStatus(EOrderStatus.PENDING);
        OrderDTO dto = service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-1", 5)));
        verify(inventoryClient).reserve("seller-1", "p-1", 3);
        assertThat(dto.getTotalCents()).isEqualTo(5000L);
    }

    @Test
    void decreasingQuantityRestocksTheDifference() {
        order.setStatus(EOrderStatus.CONFIRMED);
        service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-1", 1)));
        verify(inventoryClient).release("seller-1", "p-1", 1);
        verify(inventoryClient, never()).reserve(anyString(), anyString(), anyInt());
    }

    @Test
    void replacingAnItemRestocksTheOldAndPricesTheNewFromTheCatalog() {
        order.setStatus(EOrderStatus.PENDING);
        when(catalogClient.getProduct("p-2")).thenReturn(new ProductSnapshot("p-2", "Mug", 750L, "seller-1", "i", "APPROVED", 9));
        OrderDTO dto = service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-2", 2)));
        verify(inventoryClient).reserve("seller-1", "p-2", 2);
        verify(inventoryClient).release("seller-1", "p-1", 2);
        assertThat(dto.getItems()).singleElement().satisfies(i -> assertThat(i.getPriceCents()).isEqualTo(750L));
        assertThat(dto.getTotalCents()).isEqualTo(1500L);
    }

    @Test
    void failedDeductionIsCompensatedAndOrderUnchanged() {
        order.setStatus(EOrderStatus.PENDING);
        order.setItems(new OrderItem[] { new OrderItem("p-1", "Basket", 1, 1000L, ""), new OrderItem("p-3", "Rug", 1, 3000L, "") });
        doThrow(ApiException.conflict("Insufficient stock for product p-3")).when(inventoryClient).reserve("seller-1", "p-3", 4);
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1",
                items(new CreateOrderRequest.Item("p-1", 2), new CreateOrderRequest.Item("p-3", 5))))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
        verify(inventoryClient).release("seller-1", "p-1", 1);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void addingAnotherSellersProductIsRejected() {
        order.setStatus(EOrderStatus.PENDING);
        when(catalogClient.getProduct("p-9")).thenReturn(new ProductSnapshot("p-9", "Other", 100L, "seller-2", "", "APPROVED", 9));
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1",
                items(new CreateOrderRequest.Item("p-1", 2), new CreateOrderRequest.Item("p-9", 1))))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void editIsLockedOnceTheOrderMovesBeyondProcessing() {
        order.setStatus(EOrderStatus.SHIPPED);
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-1", 1))))
            .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void emptyItemListIsRejected() {
        order.setStatus(EOrderStatus.PENDING);
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1", items()))
            .isInstanceOf(ApiException.class);
    }

    // ---------------------------------------------------------------- 3.6 ship with platform

    private static final EcoCarrierService.ShippingLabel LABEL = new EcoCarrierService.ShippingLabel(
            new EcoCarrierService.EcoCarrier("ECP", "EcoParcel", "Carbon-Neutral Fleet", 0.12, 900),
            "WVL-ECP-ABCDEFGHJK", 120, 14.4, "--- LABEL ---");

    private com.wovely.wovely.models.Order labelOrder(EOrderStatus status) {
        var o = com.wovely.wovely.support.Orders.order("o-9", "buyer-1", "seller-1", status);
        o.setShippingAddress("Str. Florilor 3, Sibiu");
        when(orderRepository.findById("o-9")).thenReturn(java.util.Optional.of(o));
        when(orderRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> inv.getArgument(0));
        when(ecoCarrierService.generateLabel(o.getOrderNumber(), "Str. Florilor 3, Sibiu")).thenReturn(LABEL);
        return o;
    }

    @Test
    void labelStoresCarrierTrackingAndCo2AndIsAudited() {
        labelOrder(EOrderStatus.PROCESSING);
        var dto = service.generateEcoShippingLabel("o-9", false);
        org.assertj.core.api.Assertions.assertThat(dto.getTrackingNumber()).isEqualTo("WVL-ECP-ABCDEFGHJK");
        org.assertj.core.api.Assertions.assertThat(dto.getCarrierName()).isEqualTo("EcoParcel");
        org.assertj.core.api.Assertions.assertThat(dto.getEstimatedCo2Kg()).isEqualTo(14.4);
        org.assertj.core.api.Assertions.assertThat(dto.getShippingDistanceKm()).isEqualTo(120);
        org.assertj.core.api.Assertions.assertThat(dto.getEcoShippingLabel()).isEqualTo("--- LABEL ---");
        org.assertj.core.api.Assertions.assertThat(dto.getLabelGeneratedAt()).isNotNull();
        verify(auditService).record(org.mockito.ArgumentMatchers.eq("SHIPPING_LABEL_GENERATED"),
                org.mockito.ArgumentMatchers.eq("o-9"), org.mockito.ArgumentMatchers.contains("WVL-ECP-ABCDEFGHJK"));
    }

    @Test
    void sellerCannotBuyASecondLabelButAdminCanRegenerate() {
        var o = labelOrder(EOrderStatus.CONFIRMED);
        o.setEcoShippingLabel("old");
        o.setTrackingNumber("WVL-GRL-OLD");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.generateEcoShippingLabel("o-9", false))
            .isInstanceOf(com.wovely.common.error.ApiException.class).hasMessageContaining("already");
        var dto = service.regenerateShippingLabel("o-9");
        org.assertj.core.api.Assertions.assertThat(dto.getTrackingNumber()).isEqualTo("WVL-ECP-ABCDEFGHJK");
        verify(auditService).record(org.mockito.ArgumentMatchers.eq("SHIPPING_LABEL_REGENERATED"),
                org.mockito.ArgumentMatchers.eq("o-9"), org.mockito.ArgumentMatchers.contains("was WVL-GRL-OLD"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = EOrderStatus.class, names = { "CONFIRMED", "PROCESSING" },
            mode = org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE)
    void labelsOnlyBeforeShipping(EOrderStatus status) {
        labelOrder(status);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.generateEcoShippingLabel("o-9", false))
            .isInstanceOf(com.wovely.common.error.ApiException.class)
            .extracting("status").isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        verify(ecoCarrierService, never()).generateLabel(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void unknownOrderIs404() {
        when(orderRepository.findById("nope")).thenReturn(java.util.Optional.empty());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.generateEcoShippingLabel("nope", false))
            .extracting("status").isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
    }

    @Test
    void sellerCannotShipWithoutTrackingNumber() {
        var o = labelOrder(EOrderStatus.PROCESSING);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.transition(o, EOrderStatus.SHIPPED, OrderStatusPolicy.Actor.SELLER, null))
            .extracting("status").isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
        o.setTrackingNumber("WVL-ECP-X");
        service.transition(o, EOrderStatus.SHIPPED, OrderStatusPolicy.Actor.SELLER, null);
        org.assertj.core.api.Assertions.assertThat(o.getStatus()).isEqualTo(EOrderStatus.SHIPPED);
    }

    // ---------------------------------------------------------------- 8.4 money and stock travel with the order

    @Test
    void cancelRefundsAndCompletePaysOut() {
        var cancel = com.wovely.wovely.support.Orders.order("o-c", "buyer-1", "seller-1", EOrderStatus.PENDING);
        service.transition(cancel, EOrderStatus.CANCELLED, OrderStatusPolicy.Actor.BUYER, "no");
        assertThat(Instructions.money(cancel)).singleElement().satisfies(m -> {
            assertThat(m.action()).isEqualTo(Action.REFUND_ALL);
            assertThat(m.operationKey()).isEqualTo("refund:o-c");
            assertThat(m.orderId()).isEqualTo("o-c");
        });
        assertRestocks(cancel, "cancel:o-c");

        var done = com.wovely.wovely.support.Orders.order("o-d", "buyer-1", "seller-1", EOrderStatus.DELIVERED);
        service.transition(done, EOrderStatus.COMPLETED, OrderStatusPolicy.Actor.BUYER, null);
        assertThat(Instructions.money(done)).singleElement().satisfies(m -> {
            assertThat(m.action()).isEqualTo(Action.RELEASE);
            assertThat(m.operationKey()).isEqualTo("release:o-d");
        });
        org.mockito.Mockito.verifyNoInteractions(payments, inventoryClient);
    }

    @Test
    void ordersThatWereNotPaidThroughTheWalletMoveNoMoney() {
        order.setStatus(EOrderStatus.PENDING);
        order.setPaidCents(null);
        service.transition(order, EOrderStatus.CANCELLED, Actor.ADMIN, "manual sale");
        assertThat(Instructions.money(order)).isEmpty();
        assertRestocks(order, "cancel:o-1");
    }

    /** The stock was changed, then payments refuses or somebody else was faster: everything goes back. */
    @Test
    void anEditThatCannotBePaidOrSavedGivesTheStockBack() {
        order.setStatus(EOrderStatus.PENDING);
        doThrow(ApiException.conflict("Insufficient wallet balance")).when(orderHolds).matchTotal(any());
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-1", 5))))
            .hasMessageContaining("Insufficient");
        verify(inventoryClient).reserve("seller-1", "p-1", 3);
        verify(inventoryClient).release("seller-1", "p-1", 3);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void anEditOfAnOrderThatJustChangedTouchesNothing() {
        order.setStatus(EOrderStatus.PENDING);
        doThrow(new org.springframework.dao.OptimisticLockingFailureException("changed")).when(orderHolds).begin(any());
        assertThatThrownBy(() -> service.updateOrderPreProcessing("o-1", items(new CreateOrderRequest.Item("p-1", 5))))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        org.mockito.Mockito.verifyNoInteractions(inventoryClient);
    }

    @Test
    void deliveryStampsTheStartOfTheReturnWindowOnce() {
        var shipped = com.wovely.wovely.support.Orders.order("o-s", "buyer-1", "seller-1", EOrderStatus.SHIPPED);
        org.assertj.core.api.Assertions.assertThat(shipped.getDeliveredAt()).isNull();
        service.transition(shipped, EOrderStatus.DELIVERED, OrderStatusPolicy.Actor.BUYER, null);
        java.util.Date delivered = shipped.getDeliveredAt();
        org.assertj.core.api.Assertions.assertThat(delivered).isNotNull();
        service.transition(shipped, EOrderStatus.COMPLETED, OrderStatusPolicy.Actor.BUYER, null);
        org.assertj.core.api.Assertions.assertThat(shipped.getDeliveredAt()).isSameAs(delivered);
    }

    @Test
    void sellerItemEditsKeepTheDeliveryFeeInTheTotal() {
        var o = com.wovely.wovely.support.Orders.order("o-f", "buyer-1", "seller-1", EOrderStatus.PENDING); // p-1 × 2 @ 10
        o.setDeliveryOption(com.wovely.wovely.models.EDeliveryOption.ELECTRIC_VAN);
        o.setDeliveryFeeCents(1500L);
        o.recomputeTotal();
        org.assertj.core.api.Assertions.assertThat(o.getTotalCents()).isEqualTo(3500L);
        o.getItems()[0].setQuantity(1);
        o.recomputeTotal();
        org.assertj.core.api.Assertions.assertThat(o.getTotalCents()).isEqualTo(2500L);
        o.setDeliveryFeeCents(null); // manual sales and legacy orders: items only
        o.recomputeTotal();
        org.assertj.core.api.Assertions.assertThat(o.getTotalCents()).isEqualTo(1000L);
    }

    // ---------------------------------------------------------------- PLAN.md 9.1

    @Test
    void anUnverifiedBuyerCannotCheckOutAndNoStockIsTouched() {
        com.wovely.wovely.models.User u = new com.wovely.wovely.models.User("newbie", "newbie@wovely.test", "x");
        u.setId("buyer-9");
        u.setEmailVerified(false);
        var buyer = com.wovely.wovely.security.services.UserDetailsImpl.build(u);
        CreateOrderRequest request = new CreateOrderRequest();

        assertThatThrownBy(() -> service.createOrder(request, buyer)).isInstanceOf(ApiException.class)
            .extracting("status").isEqualTo(HttpStatus.FORBIDDEN);
        org.mockito.Mockito.verifyNoInteractions(inventoryClient, payments);
        verify(addressService, never()).resolveForCheckout(any(), any(), any());
    }

    // ---------------------------------------------------------------- PLAN.md 10.1 checkout outcomes

    private static com.wovely.wovely.security.services.UserDetailsImpl verifiedBuyer() {
        com.wovely.wovely.models.User u = new com.wovely.wovely.models.User("buyer", "buyer@wovely.test", "x");
        u.setId("buyer-1");
        u.setEmailVerified(true);
        return com.wovely.wovely.security.services.UserDetailsImpl.build(u);
    }

    private CreateOrderRequest checkoutOf(String... productIds) {
        List<CreateOrderRequest.Item> items = new java.util.ArrayList<>();
        for (String id : productIds) {
            when(catalogClient.getProduct(id)).thenReturn(
                    new ProductSnapshot(id, "Scarf " + id, 1000L, "seller-1", null, "APPROVED", 5));
            CreateOrderRequest.Item line = new CreateOrderRequest.Item();
            line.setProductId(id);
            line.setQuantity(1);
            items.add(line);
        }
        when(addressService.resolveForCheckout(any(), any(), any())).thenReturn("Str. Lânii 1, Cluj");
        CreateOrderRequest request = new CreateOrderRequest();
        request.setItems(items);
        request.setDeliveryOption(com.wovely.wovely.models.EDeliveryOption.BICYCLE);
        return request;
    }

    private double checkouts(String outcome) {
        var c = meters.find("wovely.checkout").tag("outcome", outcome).counter();
        return c == null ? 0 : c.count();
    }

    private void assertOnlyOutcome(String outcome) {
        for (String o : List.of("success", "out_of_stock", "insufficient_funds", "rejected", "error")) {
            assertThat(checkouts(o)).as(o).isEqualTo(o.equals(outcome) ? 1.0 : 0.0);
        }
    }

    @Test
    void successfulCheckoutCountsSuccess() {
        service.createOrder(checkoutOf("p-1"), verifiedBuyer());
        assertOnlyOutcome("success");
    }

    @Test
    void stockOutOnSecondLineCountsOnce() {
        doThrow(ApiException.conflict("Insufficient stock for product p-2")).when(inventoryClient)
                .reserve(eq("seller-1"), eq("p-2"), eq(1), anyString());

        assertThatThrownBy(() -> service.createOrder(checkoutOf("p-1", "p-2"), verifiedBuyer()))
                .isInstanceOf(ApiException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
        assertOnlyOutcome("out_of_stock");
        verify(inventoryClient).undo(eq("seller-1"), eq("p-1"), anyString()); // compensation still runs
    }

    @Test
    void walletDeclineCountsInsufficientFunds() {
        doThrow(ApiException.conflict("Insufficient wallet balance")).when(payments)
                .hold(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyLong());

        assertThatThrownBy(() -> service.createOrder(checkoutOf("p-1"), verifiedBuyer()))
                .isInstanceOf(ApiException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
        assertOnlyOutcome("insufficient_funds");
    }

    @Test
    void unverifiedEmailCountsRejected() {
        com.wovely.wovely.models.User u = new com.wovely.wovely.models.User("newbie", "newbie@wovely.test", "x");
        u.setId("buyer-9");
        u.setEmailVerified(false);

        assertThatThrownBy(() -> service.createOrder(new CreateOrderRequest(),
                com.wovely.wovely.security.services.UserDetailsImpl.build(u))).isInstanceOf(ApiException.class);
        assertOnlyOutcome("rejected");
    }

    @Test
    void inventoryOutageCountsError() {
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Inventory service unavailable")).when(inventoryClient)
                .reserve(anyString(), anyString(), anyInt(), anyString());

        assertThatThrownBy(() -> service.createOrder(checkoutOf("p-1"), verifiedBuyer()))
                .isInstanceOf(ApiException.class);
        assertOnlyOutcome("error");
    }

    // ---------------------------------------------------------------- 10.3 timers

    @Test
    void timerCancelsAsSystemWithRestockRefundAndOneAuditEntry() {
        order.setStatus(EOrderStatus.PENDING);

        service.applyTimer(order, EOrderStatus.CANCELLED, "Too late");

        Order s = saved();
        assertThat(s.getStatus()).isEqualTo(EOrderStatus.CANCELLED);
        assertThat(s.getCancellationReason()).isEqualTo("Too late");
        assertThat(s.getStatusHistory()).last().satisfies(c -> {
            assertThat(c.actorRole()).isEqualTo("SYSTEM");
            assertThat(c.actorId()).isEqualTo("system");
        });
        assertRestocks(s, "cancel:o-1");
        assertThat(Instructions.money(s)).extracting(SettlementRequested::action).containsExactly(Action.REFUND_ALL);
        verify(auditService, times(1)).record(eq("ORDER_AUTO_CANCELLED"), eq("o-1"), contains("PENDING -> CANCELLED"));
    }

    @Test
    void timerCompletionReleasesTheEscrow() {
        order.setStatus(EOrderStatus.DELIVERED);

        service.applyTimer(order, EOrderStatus.COMPLETED, "Window closed");

        assertThat(saved().getStatus()).isEqualTo(EOrderStatus.COMPLETED);
        assertThat(Instructions.money(order)).extracting(SettlementRequested::action).containsExactly(Action.RELEASE);
        assertThat(Instructions.stock(order)).isEmpty();
        verify(auditService).record(eq("ORDER_AUTO_COMPLETED"), eq("o-1"), contains("DELIVERED -> COMPLETED"));
    }
}
