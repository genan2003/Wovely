package com.wovely.notifications.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.notifications.models.EmailReceipt;

public interface EmailReceiptRepository extends MongoRepository<EmailReceipt, String> {
}
