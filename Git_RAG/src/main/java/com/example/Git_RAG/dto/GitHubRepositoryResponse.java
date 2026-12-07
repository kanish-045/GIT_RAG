package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * GitHub repository summary DTO exposed by the backend API.
 */
public record GitHubRepositoryResponse(
        Long id,
        String name,
        String fullName,
        String description,
        boolean isPrivate,
        String defaultBranch,
        String htmlUrl,
        String language,
        Instant updatedAt
) {
}
