package com.example.Git_RAG.dto;

import com.example.Git_RAG.entity.IndexingStatus;

import java.time.Instant;

/**
 * Reports persisted and live progress state for repository indexing.
 */
public record IndexingStatusResponse(
        Long connectedRepositoryId,
        IndexingStatus indexingStatus,
        String stage,
        int totalFiles,
        int processedFiles,
        int skippedUnchangedFiles,
        long indexedFileCount,
        String lastIndexedCommitSha,
        String indexingError,
        Instant lastIndexedAt
) {
}
