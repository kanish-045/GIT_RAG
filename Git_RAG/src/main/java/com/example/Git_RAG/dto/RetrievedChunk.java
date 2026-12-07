package com.example.Git_RAG.dto;

/**
 * Code chunk retrieved from PostgreSQL + pgvector ordered by cosine similarity.
 */
public record RetrievedChunk(
        Long chunkId,
        Long indexedFileId,
        String filePath,
        String language,
        int chunkIndex,
        int startLine,
        int endLine,
        String content,
        double cosineDistance,
        double similarity
) {
}
