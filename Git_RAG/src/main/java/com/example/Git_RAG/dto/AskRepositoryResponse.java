package com.example.Git_RAG.dto;

import java.util.List;

/**
 * Grounded RAG response containing the generated answer and retrieved repository source references.
 */
public record AskRepositoryResponse(
        Long repositoryId,
        String repositoryFullName,
        String question,
        String answer,
        boolean sufficientContext,
        String model,
        List<RagSourceReference> sources
) {
}
