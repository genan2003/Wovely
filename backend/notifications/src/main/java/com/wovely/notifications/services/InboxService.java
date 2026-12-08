package com.wovely.notifications.services;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.wovely.common.error.ApiException;
import com.wovely.notifications.models.Notification;
import com.wovely.notifications.payload.NotificationDto;
import com.wovely.notifications.payload.NotificationPage;
import com.wovely.notifications.realtime.SseHub;
import com.wovely.notifications.repository.NotificationRepository;

/** Reading and acknowledging one's own inbox. Every query is scoped to the caller's user id. */
@Service
public class InboxService {

    private final NotificationRepository repo;
    private final MongoTemplate mongo;
    private final SseHub sse;

    public InboxService(NotificationRepository repo, MongoTemplate mongo, SseHub sse) {
        this.repo = repo;
        this.mongo = mongo;
        this.sse = sse;
    }

    public NotificationPage page(String userId, int page, int size) {
        Page<Notification> p = repo.findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size));
        return new NotificationPage(p.getContent().stream().map(NotificationDto::of).toList(), page, size,
                p.getTotalElements(), unread(userId));
    }

    public long unread(String userId) {
        return repo.countByUserIdAndReadFalse(userId);
    }

    /** 404 for an id that is not the caller's: other people's notifications don't exist for them. */
    public void markRead(String userId, String id) {
        var result = mongo.updateFirst(new Query(where("_id").is(id).and("userId").is(userId)),
                new Update().set("read", true), Notification.class);
        if (result.getMatchedCount() == 0) {
            throw ApiException.notFound("Notification not found");
        }
        sse.unread(userId, unread(userId)); // other open tabs update their bell
    }

    public long markAllRead(String userId) {
        long updated = mongo.updateMulti(new Query(where("userId").is(userId).and("read").is(false)),
                new Update().set("read", true), Notification.class).getModifiedCount();
        sse.unread(userId, 0);
        return updated;
    }
}
