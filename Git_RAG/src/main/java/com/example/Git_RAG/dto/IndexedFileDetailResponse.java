package com.example.Git_RAG.dto;

import java.time.Instant;

/**
 * Complete indexed file payload including extracted source-code content.
 */
public record IndexedFileDetailResponse(
        Long id,
        Long connectedRepositoryId,
        String filePath,
        String fileName,
        String fileExtension,
        Long fileSize,
        String githubBlobSha,
        String language,
        String content,
        Instant createdAt,
        Instant updatedAt
) {
}
