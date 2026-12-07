package com.example.Git_RAG.dto;

import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;

import java.time.Instant;

/**
 * Workspace repository DTO returned to the frontend.
 */
public record ConnectedRepositoryResponse(
        Long id,
        Long githubRepoId,
        String name,
        String fullName,
        String description,
        String htmlUrl,
        String defaultBranch,
        RepositoryVisibility visibility,
        String language,
        Instant githubUpdatedAt,
        IndexingStatus indexingStatus,
        String lastIndexedCommitSha,
        String indexingError,
        Instant lastIndexedAt,
        long indexedFileCount,
        Instant createdAt,
        Instant updatedAt
) {
}
