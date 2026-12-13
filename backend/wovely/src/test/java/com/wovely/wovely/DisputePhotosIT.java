package com.wovely.wovely;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;
import com.wovely.common.media.MediaClient;
import com.wovely.wovely.models.DisputePhoto;
import com.wovely.wovely.models.EAccountStatus;
import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.payload.request.PhotoRequest;
import com.wovely.wovely.payload.response.DisputeView;
import com.wovely.wovely.repository.OrderRepository;
import com.wovely.wovely.security.services.UserDetailsImpl;
import com.wovely.wovely.services.DisputeService;
import com.wovely.wovely.support.AbstractMongoIT;
import com.wovely.wovely.support.Orders;

/** PLAN.md 9.2 — evidence photos: attached before the dispute is saved, released if it isn't, never while they are used. */
class DisputePhotosIT extends AbstractMongoIT {

    @Autowired DisputeService disputes;
    @MockitoSpyBean OrderRepository orders;
    @MockitoBean MediaClient media;
    @Autowired org.springframework.data.mongodb.core.MongoTemplate mongo;

    private final String buyer = "b-" + UUID.randomUUID();
    private final String seller = "s-" + UUID.randomUUID();
    private Order order;

    @BeforeEach
    void deliveredOrder() {
        Order o = Orders.order(null, buyer, seller, EOrderStatus.DELIVERED);
        o.setOrderNumber("ORD-" + UUID.randomUUID());
        o.setDeliveredAt(new Date());
        order = orders.save(o);
        when(media.attach(anyString(), anyString(), anyList(), anyString())).thenAnswer(i -> i.<List<String>>getArgument(2).stream()
                .map(id -> new MediaRef(id, "DISPUTE", "image/jpeg", 800, 600, Map.of("thumb", "/img/t/" + id, "full", "/img/f/" + id))).toList());
        as(buyer, "ROLE_USER");
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void as(String id, String role) {
        var user = new UserDetailsImpl(id, id, id + "@x.ro", "pw", List.of(new SimpleGrantedAuthority(role)), EAccountStatus.ACTIVE, null);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }

    private static List<PhotoRequest> photos(String... ids) {
        return java.util.Arrays.stream(ids).map(id -> new PhotoRequest(id, "Photo " + id)).toList();
    }

    private DisputeView open(String... ids) {
        return disputes.open(order.getId(), EDisputeReason.NOT_AS_DESCRIBED, "Wrong colour", photos(ids));
    }

    private String target() {
        return "dispute:" + order.getId();
    }

    @Test
    void everybodysPhotosAreAttachedAsTheirOwnAndShownInTheThread() {
        open("m-1", "m-2");
        verify(media).attach(buyer, "DISPUTE", List.of("m-1", "m-2"), target());
        as(seller, "ROLE_SELLER");
        disputes.respond(order.getId(), false, "As in the listing", photos("m-3"));
        verify(media).attach(seller, "DISPUTE", List.of("m-3"), target());
        DisputeView v = disputes.message(order.getId(), "And the label", photos("m-4"));

        assertThat(v.messages()).extracting(m -> m.photos().stream().map(DisputePhoto::mediaId).toList())
                .containsExactly(List.of("m-1", "m-2"), List.of("m-3"), List.of("m-4"));
        assertThat(v.messages().get(0).photos().get(0)).satisfies(p -> {
            assertThat(p.alt()).isEqualTo("Photo m-1");
            assertThat(p.width()).isEqualTo(800);
            assertThat(p.urls()).containsEntry("thumb", "/img/t/m-1");
        });
        verify(media, never()).release(any(), any());
    }

    @Test
    void withoutPhotosTheMediaServiceIsNotNeeded() {
        open();
        disputes.message(order.getId(), "text only", null);
        verifyNoInteractions(media);
    }

    /** Media says 403 for somebody else's photo, 400 for one uploaded for something else: nothing is opened. */
    @Test
    void aPhotoMediaRefusesStopsEverything() {
        when(media.attach(any(), any(), any(), any())).thenThrow(ApiException.forbidden("Photo m-9 belongs to someone else"));
        assertThatThrownBy(() -> open("m-9")).hasMessageContaining("someone else").extracting("status").hasToString("403 FORBIDDEN");
        assertThat(orders.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(EOrderStatus.DELIVERED);
    }

    @Test
    void aRefusedDisputeAttachesNothing() {
        as(seller, "ROLE_SELLER");
        assertThatThrownBy(() -> open("m-1")).extracting("status").hasToString("403 FORBIDDEN");
        verifyNoInteractions(media);
    }

    @Test
    void photosOfAFailedSaveAreReleased() {
        doThrow(new OptimisticLockingFailureException("changed")).when(orders).save(any(Order.class));
        assertThatThrownBy(() -> open("m-1")).isInstanceOf(OptimisticLockingFailureException.class);
        verify(media).release(List.of("m-1"), target());
    }

    /** The save worked, only its answer got lost: releasing the photo would let its owner delete evidence. */
    @Test
    void photosThatWereSavedAfterAllStayAttached() {
        doAnswer(i -> {
            mongo.save(i.<Order>getArgument(0));
            throw new DataAccessResourceFailureException("answer lost");
        }).when(orders).save(any(Order.class));
        assertThatThrownBy(() -> open("m-1")).isInstanceOf(DataAccessResourceFailureException.class);
        verify(media, never()).release(any(), any());
    }

    @Test
    void whenNobodyCanTellThePhotosStayAttached() {
        doThrow(new DataAccessResourceFailureException("mongo away")).when(orders).save(any(Order.class));
        doThrow(new DataAccessResourceFailureException("mongo away")).when(orders).existsByIdAndDisputeMessagesPhotosMediaId(any(), any());
        assertThatThrownBy(() -> open("m-1")).isInstanceOf(DataAccessResourceFailureException.class);
        verify(media, never()).release(any(), any());
        reset(orders);
    }

    @Test
    void aPhotoIsUsedOncePerDispute() {
        open("m-1");
        assertThatThrownBy(() -> disputes.message(order.getId(), "again", photos("m-1"))).extracting("status").hasToString("409 CONFLICT");
        assertThatThrownBy(() -> disputes.message(order.getId(), "twice", photos("m-2", "m-2"))).extracting("status").hasToString("400 BAD_REQUEST");
        verify(media, never()).release(any(), any());
    }

    @Test
    void noPhotosForAnEndedDispute() {
        open();
        disputes.withdraw(order.getId());
        assertThatThrownBy(() -> disputes.message(order.getId(), "late", photos("m-1"))).extracting("status").hasToString("409 CONFLICT");
        verifyNoInteractions(media);
    }
}
