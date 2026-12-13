package com.wovely.wovely.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.DisputeChanged;
import com.wovely.common.events.DisputeChanged.Kind;
import com.wovely.common.events.outbox.OutboxEvent;
import com.wovely.common.media.MediaClient;
import com.wovely.wovely.models.Dispute;
import com.wovely.wovely.models.DisputeMessage;
import com.wovely.wovely.models.DisputePhoto;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.EReturnStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.payload.request.PhotoRequest;
import com.wovely.wovely.payload.response.DisputeView;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.repository.ReturnRequestRepository;
import com.wovely.wovely.security.OwnershipGuard;
import com.wovely.wovely.security.services.UserDetailsImpl;
import com.wovely.wovely.services.OrderStatusPolicy.Actor;

/**
 * Disputes (PLAN.md 9.2, ADR 0018). The only code that moves an order into or out of {@code DISPUTED}. The dispute is part
 * of the order, so a decision, the order's status and the money instructions are one save: of two people deciding at the
 * same moment one succeeds, and the other's save fails without any effect.
 */
@Service
public class DisputeService {

    private static final Logger log = LoggerFactory.getLogger(DisputeService.class);

    public static final int MAX_MESSAGES = 50;
    static final int BATCH = 200;
    /** Ten messages in a row are one notice for the other side. */
    static final Duration MESSAGE_NOTICE_EVERY = Duration.ofHours(1);

    private final OrderRepository orders;
    private final ReturnRequestRepository returns;
    private final OrderService orderService;
    private final OwnershipGuard ownership;
    private final AuditService audit;
    private final MediaClient media;
    private final MongoTemplate mongo;
    private final Clock clock;
    private final Duration responseTime;

    public DisputeService(OrderRepository orders, ReturnRequestRepository returns, OrderService orderService,
            OwnershipGuard ownership, AuditService audit, MediaClient media, MongoTemplate mongo, Clock clock,
            @Value("${disputes.response-time:PT72H}") Duration responseTime) {
        this.orders = orders;
        this.returns = returns;
        this.orderService = orderService;
        this.ownership = ownership;
        this.audit = audit;
        this.media = media;
        this.mongo = mongo;
        this.clock = clock;
        this.responseTime = responseTime;
    }

    // ------------------------------------------------------------------ opening

    /** The buyer reports a problem; the seller gets {@code disputes.response-time} to answer. */
    public DisputeView open(String orderId, EDisputeReason reason, String text, List<PhotoRequest> photos) {
        Order order = orderService.requireOrder(orderId);
        UserDetailsImpl me = requireExactly(order.getBuyerId());
        DisputeRules.refusal(order, reason, returns.findByOrderId(orderId), clock.instant()).ifPresent(why -> {
            throw ApiException.conflict(why);
        });
        return withPhotos(order, me, photos, evidence -> {
            Dispute d = begin(order, reason, Actor.BUYER, me, text, evidence);
            d.setState(EDisputeState.OPEN);
            d.setRespondBy(Date.from(clock.instant().plus(responseTime)));
            announce(order, Kind.OPENED, Actor.BUYER);
            return save(order, "DISPUTE_OPENED", reason + ": " + text);
        });
    }

    /** An admin puts an order on hold, for any reason and in any status that isn't final. No answer is awaited. */
    public DisputeView openAsAdmin(String orderId, String text) {
        Order order = orderService.requireOrder(orderId);
        if (order.getStatus() == EOrderStatus.DISPUTED || OrderStatusPolicy.isTerminal(order.getStatus())) {
            throw ApiException.conflict("An order that is " + order.getStatus() + " can't be put on hold");
        }
        if (order.getDispute() != null && order.getDispute().isDecided()) {
            throw ApiException.conflict("The dispute about this order was decided; that is final");
        }
        if (returns.findByOrderId(orderId).stream().anyMatch(r -> !EReturnStatus.fromStored(r.getStatus()).isTerminal())) {
            throw ApiException.conflict("Finish the return of this order first");
        }
        Dispute d = begin(order, EDisputeReason.OTHER, Actor.ADMIN, ownership.requireUser(),
                text == null || text.isBlank() ? "Put on hold by Wovely" : text, List.of());
        d.setState(EDisputeState.UNDER_REVIEW);
        d.setRespondBy(null);
        announce(order, Kind.HELD, Actor.ADMIN);
        return save(order, "DISPUTE_OPENED", "By an admin: " + text);
    }

    private Dispute begin(Order order, EDisputeReason reason, Actor by, UserDetailsImpl me, String text,
            List<DisputePhoto> photos) {
        Dispute d = order.getDispute() == null ? new Dispute() : order.getDispute(); // withdrawn before: same thread
        d.setReason(reason);
        d.setOpenedBy(by.name());
        d.setOpenedAt(now());
        d.setSellerSilent(false);
        d.setPreviousStatus(order.getStatus());
        d.setDecidedAt(null);
        d.setDecidedBy(null);
        requireRoom(d);
        d.getMessages().add(new DisputeMessage(me.getId(), by.name(), now(), text.trim(), photos));
        order.setDispute(d);
        orderService.changeStatus(order, EOrderStatus.DISPUTED, by, by == Actor.ADMIN ? text : "Problem reported");
        return d;
    }

    // ------------------------------------------------------------------ talking

    public DisputeView get(String orderId) {
        Order order = orderService.requireOrder(orderId);
        ownership.requireAnyOf(order.getBuyerId(), order.getSellerId());
        requireDispute(order);
        return view(order);
    }

    /** Adds a message in one atomic update: people writing at the same time don't get in each other's way. */
    public DisputeView message(String orderId, String text, List<PhotoRequest> photos) {
        Order order = orderService.requireOrder(orderId);
        UserDetailsImpl me = ownership.requireAnyOf(order.getBuyerId(), order.getSellerId());
        requireActive(order);
        return withPhotos(order, me, photos, evidence -> {
            Actor role = roleOf(order, me);
            Update add = new Update().push("dispute.messages",
                    new DisputeMessage(me.getId(), role.name(), now(), text.trim(), evidence));
            Date last = order.getDispute().getAnnounced().get(role.name());
            if (last == null || last.toInstant().isBefore(clock.instant().minus(MESSAGE_NOTICE_EVERY))) {
                add.set("dispute.announced." + role.name(), now()).push("outbox", event(order, Kind.MESSAGE, role, me.getId()));
            }
            Order updated = mongo.findAndModify(
                    new Query(where("_id").is(orderId).and("dispute.state").in(EDisputeState.ACTIVE)
                            .and("dispute.messages." + (MAX_MESSAGES - 1)).exists(false)),
                    add, FindAndModifyOptions.options().returnNew(true), Order.class);
            if (updated == null) {
                throw ApiException.conflict("This dispute takes no more messages");
            }
            return view(updated);
        });
    }

    // ------------------------------------------------------------------ ending

    /** The seller gives the money back ({@code refund}), at any time before a decision, or contests the claim. */
    public DisputeView respond(String orderId, boolean refund, String text, List<PhotoRequest> photos) {
        Order order = orderService.requireOrder(orderId);
        UserDetailsImpl me = requireExactly(order.getSellerId());
        Dispute d = requireActive(order);
        boolean said = text != null && !text.isBlank();
        if (!refund && d.getState() != EDisputeState.OPEN) {
            throw ApiException.conflict("This dispute is with an admin already; you can add a message");
        }
        if (!said && (!refund || (photos != null && !photos.isEmpty()))) {
            throw ApiException.badRequest(refund ? "Say something about the photos" : "Say why you contest this");
        }
        return withPhotos(order, me, photos, evidence -> answer(order, me, refund, said ? text.trim() : null, evidence));
    }

    private DisputeView answer(Order order, UserDetailsImpl me, boolean refund, String text, List<DisputePhoto> evidence) {
        Dispute d = order.getDispute();
        if (text != null) {
            requireRoom(d);
            d.getMessages().add(new DisputeMessage(me.getId(), Actor.SELLER.name(), now(), text, evidence));
        }
        if (refund) {
            end(order, EDisputeState.REFUNDED, null, me);
            orderService.changeStatus(order, EOrderStatus.REFUNDED, Actor.SELLER, "The seller agreed to a refund");
            announce(order, Kind.SELLER_REFUNDED, Actor.SELLER);
            return save(order, "DISPUTE_REFUNDED_BY_SELLER", d.getRefundCents() + " cents");
        }
        d.setState(EDisputeState.UNDER_REVIEW);
        announce(order, Kind.CONTESTED, Actor.SELLER);
        return save(order, "DISPUTE_CONTESTED", text);
    }

    /** Whoever opened it takes it back; the order goes on where it was. */
    public DisputeView withdraw(String orderId) {
        Order order = orderService.requireOrder(orderId);
        UserDetailsImpl me = ownership.requireAnyOf(order.getBuyerId());
        Dispute d = requireActive(order);
        boolean admin = Actor.ADMIN.name().equals(d.getOpenedBy());
        if (admin && !OwnershipGuard.isAdmin(me)) {
            throw ApiException.forbidden("Only Wovely can release this order");
        }
        if (!admin && !me.getId().equals(order.getBuyerId())) {
            throw ApiException.conflict("Only the buyer can withdraw this dispute; decide it instead");
        }
        d.setState(EDisputeState.WITHDRAWN);
        d.setDecidedAt(now());
        d.setDecidedBy(me.getId());
        orderService.changeStatus(order, d.getPreviousStatus(), admin ? Actor.ADMIN : Actor.BUYER, "Dispute withdrawn");
        announce(order, Kind.WITHDRAWN, admin ? Actor.ADMIN : Actor.BUYER);
        return save(order, "DISPUTE_WITHDRAWN", "Back to " + d.getPreviousStatus());
    }

    /**
     * An admin's decision; final.
     *
     * @param outcome     REFUNDED, SELLER_PAID or SPLIT
     * @param refundCents for a split: what the buyer gets; more than nothing and less than everything left
     */
    public DisputeView decide(String orderId, EDisputeState outcome, Long refundCents, String explanation) {
        Order order = orderService.requireOrder(orderId);
        Dispute d = requireActive(order);
        if (d.getState() != EDisputeState.UNDER_REVIEW) {
            throw ApiException.conflict("The seller can still answer until " + d.getRespondBy().toInstant());
        }
        if (outcome == EDisputeState.SPLIT
                && (refundCents == null || refundCents <= 0 || refundCents >= refundableCents(order))) {
            throw ApiException.badRequest("The buyer's share must be more than 0 and less than "
                    + com.wovely.common.money.Money.toDecimal(refundableCents(order)) + " RON");
        }
        UserDetailsImpl me = ownership.requireUser();
        d.setExplanation(explanation.trim());
        switch (outcome) {
            case REFUNDED -> {
                end(order, outcome, null, me);
                orderService.changeStatus(order, EOrderStatus.REFUNDED, Actor.ADMIN, explanation);
            }
            case SELLER_PAID -> {
                end(order, outcome, 0L, me);
                orderService.changeStatus(order, EOrderStatus.COMPLETED, Actor.ADMIN, explanation);
            }
            case SPLIT -> {
                end(order, outcome, refundCents, me);
                SettlementInstructions.refundDispute(order, refundCents);
                orderService.changeStatus(order, EOrderStatus.COMPLETED, Actor.ADMIN, explanation);
            }
            default -> throw ApiException.badRequest("outcome must be REFUNDED, SELLER_PAID or SPLIT");
        }
        announce(order, Kind.DECIDED, Actor.ADMIN);
        return save(order, "DISPUTE_DECIDED", outcome + (refundCents == null ? "" : ", " + refundCents + " cents to the buyer")
                + ": " + explanation);
    }

    private void end(Order order, EDisputeState state, Long refundCents, UserDetailsImpl by) {
        Dispute d = order.getDispute();
        d.setState(state);
        d.setRefundCents(refundCents == null ? Long.valueOf(refundableCents(order)) : refundCents == 0 ? null : refundCents);
        d.setDecidedAt(now());
        d.setDecidedBy(by.getId());
    }

    /** Disputes the seller didn't answer in time go to an admin. Can be repeated: each is one save. */
    public int escalateOverdue() {
        int passed = 0;
        for (Order order : mongo.find(new Query(where("dispute.state").is(EDisputeState.OPEN)
                .and("dispute.respondBy").lt(now())).limit(BATCH), Order.class)) {
            try {
                order.getDispute().setState(EDisputeState.UNDER_REVIEW);
                order.getDispute().setSellerSilent(true);
                announce(order, Kind.ESCALATED, Actor.SYSTEM);
                save(order, "DISPUTE_ESCALATED", "The seller didn't answer in time");
                passed++;
            } catch (OptimisticLockingFailureException e) {
                log.info("Dispute of order {} changed at the deadline; looking again later", order.getId());
            } catch (RuntimeException e) {
                log.error("Dispute of order {} could not be passed to an admin yet", order.getId(), e);
            }
        }
        return passed;
    }

    // ------------------------------------------------------------------ photos

    /**
     * Attaches the caller's photos, then makes the change that shows them. Attached photos can't be deleted by their owner.
     * If the change fails they are released, but only once it is certain that the dispute doesn't show them: a save whose
     * answer got lost may have worked, and nobody should be able to delete evidence then.
     */
    private DisputeView withPhotos(Order order, UserDetailsImpl me, List<PhotoRequest> photos,
            Function<List<DisputePhoto>, DisputeView> change) {
        if (photos == null || photos.isEmpty()) {
            return change.apply(List.of());
        }
        Map<String, String> alts = new LinkedHashMap<>();
        for (PhotoRequest p : photos) {
            if (alts.put(p.mediaId().trim(), p.alt().trim()) != null) {
                throw ApiException.badRequest("The same photo is listed twice");
            }
        }
        if (order.getDispute() != null && order.getDispute().getMessages().stream().flatMap(m -> m.photos().stream())
                .anyMatch(p -> alts.containsKey(p.mediaId()))) {
            throw ApiException.conflict("This photo is in the dispute already");
        }
        List<String> ids = List.copyOf(alts.keySet());
        String target = "dispute:" + order.getId();
        List<DisputePhoto> evidence = media.attach(me.getId(), "DISPUTE", ids, target).stream()
                .map(ref -> DisputePhoto.of(ref, alts.get(ref.id()))).toList();
        try {
            return change.apply(evidence);
        } catch (RuntimeException e) {
            releaseUnlessUsed(order.getId(), ids, target);
            throw e;
        }
    }

    private void releaseUnlessUsed(String orderId, List<String> ids, String target) {
        try {
            if (ids.stream().noneMatch(id -> orders.existsByIdAndDisputeMessagesPhotosMediaId(orderId, id))) {
                media.release(ids, target);
            }
        } catch (RuntimeException e) {
            log.warn("Photos {} stay attached to {}: nobody can tell whether it shows them ({})", ids, target, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ queue

    public record DisputePage(List<DisputeView> disputes, long total, long waiting) {
    }

    /** For admins: one state, or everything active with those waiting for a decision first; oldest first. */
    public DisputePage page(EDisputeState state, int page, int size) {
        Query q = new Query(where("dispute.state").in(state == null ? EDisputeState.ACTIVE : List.of(state)));
        long total = mongo.count(q, Order.class);
        q.with(PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 100)),
                Sort.by(Sort.Order.desc("dispute.state"), Sort.Order.asc("dispute.openedAt"))));
        long waiting = mongo.count(new Query(where("dispute.state").is(EDisputeState.UNDER_REVIEW)), Order.class);
        return new DisputePage(mongo.find(q, Order.class).stream().map(this::view).toList(), total, waiting);
    }

    // ------------------------------------------------------------------ helpers

    /** Queues the news in the order's outbox, so it goes out if and only if the caller's save succeeds. */
    private void announce(Order order, Kind kind, Actor by) {
        UserDetailsImpl me = OwnershipGuard.current();
        order.getOutbox().add(event(order, kind, by, me == null ? "system" : me.getId()));
    }

    private OutboxEvent event(Order order, Kind kind, Actor by, String actorId) {
        Dispute d = order.getDispute();
        String id = UUID.randomUUID().toString();
        return OutboxEvent.of(DisputeChanged.EXCHANGE, DisputeChanged.ROUTING_KEY, id,
                new DisputeChanged(id, order.getId(), order.getOrderNumber(), order.getBuyerId(), order.getSellerId(), kind,
                        d.getState().name(), by.name(), actorId, kind == Kind.OPENED ? d.getRespondBy().toInstant() : null,
                        d.isDecided() ? d.getRefundCents() : null, clock.instant()));
    }

    private DisputeView save(Order order, String action, String details) {
        order.setUpdatedAt(now());
        Order saved = orders.save(order);
        audit.record(action, order.getId(), details);
        return view(saved);
    }

    private DisputeView view(Order order) {
        UserDetailsImpl me = OwnershipGuard.current();
        return DisputeView.of(order, me == null ? null : roleOf(order, me), refundableCents(order));
    }

    private static Actor roleOf(Order order, UserDetailsImpl me) {
        return me.getId().equals(order.getBuyerId()) ? Actor.BUYER : me.getId().equals(order.getSellerId()) ? Actor.SELLER : Actor.ADMIN;
    }

    /** Paid minus what returns gave back already. */
    private static long refundableCents(Order order) {
        long paid = order.getPaidCents() == null ? 0 : order.getPaidCents();
        return Math.max(0, paid - (order.getRefundedCents() == null ? 0 : order.getRefundedCents()));
    }

    /** Not even an admin may speak for the buyer or the seller. */
    private UserDetailsImpl requireExactly(String userId) {
        UserDetailsImpl me = ownership.requireUser();
        if (!me.getId().equals(userId)) {
            throw ApiException.forbidden("You do not have access to this resource");
        }
        return me;
    }

    private static Dispute requireDispute(Order order) {
        if (order.getDispute() == null) {
            throw ApiException.notFound("This order has no dispute");
        }
        return order.getDispute();
    }

    private static Dispute requireActive(Order order) {
        Dispute d = requireDispute(order);
        if (!d.isActive()) {
            throw ApiException.conflict("This dispute has ended");
        }
        return d;
    }

    private static void requireRoom(Dispute d) {
        if (d.getMessages().size() >= MAX_MESSAGES) {
            throw ApiException.conflict("This dispute takes no more messages");
        }
    }

    private Date now() {
        return Date.from(clock.instant());
    }
}
