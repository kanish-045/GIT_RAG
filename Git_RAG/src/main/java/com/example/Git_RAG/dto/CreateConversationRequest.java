package com.example.Git_RAG.dto;

/**
 * Request payload to create a new conversation for an owned connected repository.
 */
public record CreateConversationRequest(
        String title
) {
}
