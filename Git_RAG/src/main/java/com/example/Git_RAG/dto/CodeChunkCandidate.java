package com.example.Git_RAG.dto;

/**
 * Immutable representation of an extracted source-code chunk prior to embedding or persistence.
 */
public record CodeChunkCandidate(
        String filePath,
        String chunkType,
        String symbolName,
        int startLine,
        int endLine,
        String content,
        int chunkIndex,
        String language,
        String githubBlobSha
) {
}
