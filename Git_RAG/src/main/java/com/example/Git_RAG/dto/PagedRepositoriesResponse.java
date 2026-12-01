package com.example.Git_RAG.dto;

import java.util.List;

/**
 * Paginated wrapper for GitHub repository listings.
 */
public record PagedRepositoriesResponse(
        List<GitHubRepositoryResponse> repositories,
        int page,
        int perPage,
        boolean hasNext,
        boolean hasPrevious,
        Integer nextPage,
        Integer previousPage,
        Integer lastPage
) {
}
