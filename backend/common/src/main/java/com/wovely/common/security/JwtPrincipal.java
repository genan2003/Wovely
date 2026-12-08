package com.wovely.common.security;

import java.util.List;

/**
 * Authenticated caller, built from the JWT issued by the core service
 * ({@code sub} = username, {@code uid} = user id, {@code roles} = granted roles),
 * or from the internal API key for service-to-service calls. {@code emailVerified} comes from the {@code ev} claim
 * (PLAN.md 9.1): an unverified account may browse and chat but not check out or publish listings.
 */
public record JwtPrincipal(String userId, String username, List<String> roles, boolean emailVerified) {

    /** A caller whose email counts as verified (services, tokens from before PLAN.md 9.1, tests). */
    public JwtPrincipal(String userId, String username, List<String> roles) {
        this(userId, username, roles, true);
    }

    public static final String SERVICE_ROLE = "ROLE_SERVICE";

    public static JwtPrincipal service() {
        return new JwtPrincipal("service", "service", List.of(SERVICE_ROLE));
    }

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }

    public boolean isAdmin() {
        return hasRole("ROLE_ADMIN");
    }
}
