package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Simple status message response payload.
 */
public record ApiMessageResponse(
        String message,
        Instant timestamp
) {
}
