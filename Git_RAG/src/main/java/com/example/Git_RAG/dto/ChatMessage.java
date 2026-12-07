package com.example.Git_RAG.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Set;

/**
 * Immutable chat message sent to local Ollama POST /api/chat.
 */
public record ChatMessage(
        @JsonProperty("role") String role,
        @JsonProperty("content") String content
) {

    public static final String ROLE_SYSTEM = "system";
    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";

    private static final Set<String> SUPPORTED_ROLES = Set.of(ROLE_SYSTEM, ROLE_USER, ROLE_ASSISTANT);

    public ChatMessage {
        if (role == null || !SUPPORTED_ROLES.contains(role)) {
            throw new IllegalArgumentException(
                    "Unsupported chat role '" + role + "'. Supported roles: system, user, assistant."
            );
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("ChatMessage content must not be blank.");
        }
    }

    public static ChatMessage system(String content) {
        return new ChatMessage(ROLE_SYSTEM, content);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage(ROLE_USER, content);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage(ROLE_ASSISTANT, content);
    }
}
