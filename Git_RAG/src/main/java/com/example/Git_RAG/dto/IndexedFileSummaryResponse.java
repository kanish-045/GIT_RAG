package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Metadata summary for an indexed repository file (excludes file body for lightweight listings).
 */
public record IndexedFileSummaryResponse(
        Long id,
        Long connectedRepositoryId,
        String filePath,
        String fileName,
        String fileExtension,
        Long fileSize,
        String githubBlobSha,
        String language,
        Instant createdAt,
        Instant updatedAt
) {
}
