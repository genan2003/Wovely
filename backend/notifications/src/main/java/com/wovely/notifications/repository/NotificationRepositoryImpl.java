package com.wovely.notifications.repository;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import com.wovely.notifications.models.ENotificationType;
import com.wovely.notifications.models.Notification;

class NotificationRepositoryImpl implements NotificationRepositoryCustom {

    static final int DIGEST_BATCH = 1000;

    private final MongoTemplate mongo;

    NotificationRepositoryImpl(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public List<Notification> findDigestCandidates(Instant before) {
        return mongo.find(new Query(where("type").is(ENotificationType.CHAT).and("read").is(false)
                .and("digestedAt").is(null).and("createdAt").lt(before))
                .with(Sort.by("createdAt")).limit(DIGEST_BATCH), Notification.class);
    }

    @Override
    public void markDigested(List<String> ids, Instant at) {
        mongo.updateMulti(new Query(where("_id").in(ids)), new Update().set("digestedAt", at), Notification.class);
    }
}
