package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Summary representation of a user conversation scoped to a connected repository.
 */
public record ConversationSummaryResponse(
        Long id,
        Long repositoryId,
        String repositoryFullName,
        String title,
        long messageCount,
        Instant createdAt,
        Instant updatedAt
) {
}
