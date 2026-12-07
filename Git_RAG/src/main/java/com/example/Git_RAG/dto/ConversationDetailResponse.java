package com.example.Git_RAG.dto;

import java.time.Instant;
import java.util.List;

/**
 * Full conversation metadata and ordered message history.
 */
public record ConversationDetailResponse(
        Long id,
        Long repositoryId,
        String repositoryFullName,
        String title,
        Instant createdAt,
        Instant updatedAt,
        List<ConversationMessageResponse> messages
) {
}
