package com.example.Git_RAG.dto;

/**
 * Grounded repository source citation returned alongside a RAG answer.
 */
public record RagSourceReference(
        int sourceIndex,
        Long chunkId,
        Long indexedFileId,
        String filePath,
        String language,
        int chunkIndex,
        int startLine,
        int endLine,
        double similarity
) {
}
