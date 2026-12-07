package com.example.Git_RAG.dto;

/**
 * Pairs a source code chunk candidate with its validated local embedding vector.
 */
public record EmbeddedCodeChunk(
        CodeChunkCandidate chunk,
        float[] embedding
) {
}
