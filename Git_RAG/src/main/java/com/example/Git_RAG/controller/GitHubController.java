package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.GitHubService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Exposes authenticated GitHub repository endpoints scoped strictly to the signed-in user.
 */
@RestController
@RequestMapping("/api/github")
public class GitHubController {

    private final GitHubService gitHubService;

    public GitHubController(GitHubService gitHubService) {
        this.gitHubService = gitHubService;
    }

    /**
     * Retrieves paginated GitHub repositories for the currently authenticated user.
     */
    @GetMapping("/repositories")
    public ResponseEntity<PagedRepositoriesResponse> getRepositories(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "per_page", defaultValue = "30") int perPage
    ) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        PagedRepositoriesResponse response =
                gitHubService.getAuthenticatedUserRepositories(principal.getUserId(), page, perPage);
        return ResponseEntity.ok(response);
    }
}
