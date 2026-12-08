package com.wovely.wovely.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.wovely.models.EEmailTokenPurpose;
import com.wovely.wovely.models.EmailToken;

public interface EmailTokenRepository extends MongoRepository<EmailToken, String> {

    void deleteByUserIdAndPurposeAndUsedAtIsNull(String userId, EEmailTokenPurpose purpose);
}
