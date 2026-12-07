package com.example.Git_RAG.dto;

import java.time.LocalDateTime;

/**
 * Persisted row representation read back from the PostgreSQL code_chunks table.
 */
public record PersistedCodeChunk(
        Long id,
        Long indexedFileId,
        int chunkIndex,
        int startLine,
        int endLine,
        String content,
        float[] embedding,
        LocalDateTime createdAt
) {
}
