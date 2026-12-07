package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.AskRepositoryRequest;
import com.example.Git_RAG.dto.AskRepositoryResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.RagQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes repository-scoped RAG question answering over indexed code chunks.
 */
@RestController
@RequestMapping("/api/connected-repositories/{id}")
public class RepositoryRagController {

    private final RagQueryService ragQueryService;

    public RepositoryRagController(RagQueryService ragQueryService) {
        this.ragQueryService = ragQueryService;
    }

    /**
     * Answers a natural-language question grounded in retrieved chunks from the owned repository.
     */
    @PostMapping("/ask")
    public ResponseEntity<AskRepositoryResponse> askRepository(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id,
            @RequestBody(required = false) AskRepositoryRequest request
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        AskRepositoryResponse response = ragQueryService.askQuestion(authenticated.getUserId(), id, request);
        return ResponseEntity.ok(response);
    }

    private GitHubUserPrincipal requirePrincipal(GitHubUserPrincipal principal) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        return principal;
    }
}
