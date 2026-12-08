package com.wovely.notifications.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.notifications.models.Notification;

public interface NotificationRepository extends MongoRepository<Notification, String>, NotificationRepositoryCustom {

    Page<Notification> findByUserIdOrderByCreatedAtDesc(String userId, Pageable page);

    long countByUserIdAndReadFalse(String userId);
}
