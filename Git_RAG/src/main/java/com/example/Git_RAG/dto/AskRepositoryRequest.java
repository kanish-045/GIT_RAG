package com.example.Git_RAG.dto;

/**
 * Request payload for asking a question against an indexed connected repository.
 */
public record AskRepositoryRequest(
        String question,
        Integer topK
) {
    public AskRepositoryRequest(String question) {
        this(question, null);
    }
}
