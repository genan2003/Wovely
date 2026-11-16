package com.wovely.media.repository;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.media.models.EMediaStatus;
import com.wovely.media.models.Media;

public interface MediaRepository extends MongoRepository<Media, String> {

    long countByOwnerIdAndStatus(String ownerId, EMediaStatus status);
}
