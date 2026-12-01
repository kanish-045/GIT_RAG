package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Public user profile returned to the frontend. Never includes OAuth tokens.
 */
public record UserProfileResponse(
        Long id,
        Long githubId,
        String username,
        String name,
        String email,
        String avatarUrl,
        Instant createdAt,
        Instant updatedAt
) {
}
