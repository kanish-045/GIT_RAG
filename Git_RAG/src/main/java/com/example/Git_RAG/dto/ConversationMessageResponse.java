package com.example.Git_RAG.dto;

import com.example.Git_RAG.entity.MessageRole;

import java.time.Instant;
import java.util.List;

/**
 * Ordered persisted message representation returned inside a conversation history response.
 */
public record ConversationMessageResponse(
        Long id,
        int sequenceNumber,
        MessageRole role,
        String content,
        Boolean sufficientContext,
        String model,
        List<RagSourceReference> sources,
        Instant createdAt
) {
}
