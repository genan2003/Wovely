package com.wovely.wovely.controllers;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.common.error.ApiException;
import com.wovely.wovely.repository.UserRepository;

/** User facts other services need (internal API key only). */
@RestController
@RequestMapping("/internal/users")
public class InternalUserController {

    /** Where and how to address a user; nothing else leaves core (PLAN.md 8.3: events carry ids only). */
    public record Contact(String id, String username, String email, String fullName) {
    }

    private final UserRepository users;

    public InternalUserController(UserRepository users) {
        this.users = users;
    }

    /** Used by the notification service to send emails. */
    @GetMapping("/{id}/contact")
    public Contact contact(@PathVariable String id) {
        return users.findById(id)
                .map(u -> new Contact(u.getId(), u.getUsername(), u.getEmail(), u.getFullName()))
                .orElseThrow(() -> ApiException.notFound("User not found"));
    }
}
