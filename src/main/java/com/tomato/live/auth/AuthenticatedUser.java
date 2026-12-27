package com.tomato.live.auth;

import com.tomato.live.user.Role;

import java.util.UUID;

/**
 * Lightweight authenticated principal stored in Spring SecurityContext.
 * Populated from verified JWT claims on every request (no DB hit per request).
 */
public record AuthenticatedUser(
        UUID userId,
        String email,
        Role role
) {
}
