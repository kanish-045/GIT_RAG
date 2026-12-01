package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Consistent JSON error payload for API exceptions and auth failures.
 */
public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path
) {
}
