package com.wovely.wovely.repository;

import java.util.Optional;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.wovely.wovely.models.User;

public interface UserRepository extends MongoRepository<User, String> {
    Optional<User> findByUsername(String username);

    Boolean existsByUsername(String username);

    Boolean existsByEmail(String email);

    java.util.Optional<User> findByEmail(String email);
}
