package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.IndexedFileDetailResponse;
import com.example.Git_RAG.dto.IndexedFileSummaryResponse;
import com.example.Git_RAG.dto.IndexingStatusResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.RepositoryIndexingService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Endpoints for triggering background repository indexing, monitoring progress, and inspecting extracted files.
 */
@RestController
@RequestMapping("/api/connected-repositories/{id}")
public class RepositoryIndexingController {

    private final RepositoryIndexingService repositoryIndexingService;

    public RepositoryIndexingController(RepositoryIndexingService repositoryIndexingService) {
        this.repositoryIndexingService = repositoryIndexingService;
    }

    /**
     * Triggers an asynchronous indexing job for the authenticated user's connected repository.
     */
    @PostMapping("/index")
    public ResponseEntity<IndexingStatusResponse> startIndexing(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        IndexingStatusResponse status = repositoryIndexingService.startIndexing(authenticated.getUserId(), id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
    }

    /**
     * Returns current indexing status and live progress for the owned connected repository.
     */
    @GetMapping("/index/status")
    public ResponseEntity<IndexingStatusResponse> getIndexingStatus(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(repositoryIndexingService.getIndexingStatus(authenticated.getUserId(), id));
    }

    /**
     * Lists indexed files for the owned connected repository with optional search/language filters.
     */
    @GetMapping("/files")
    public ResponseEntity<List<IndexedFileSummaryResponse>> getIndexedFiles(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String language
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(
                repositoryIndexingService.getIndexedFiles(authenticated.getUserId(), id, search, language)
        );
    }

    /**
     * Returns metadata and extracted source-code content for a single indexed file.
     */
    @GetMapping("/files/{fileId}")
    public ResponseEntity<IndexedFileDetailResponse> getIndexedFileDetail(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id,
            @PathVariable Long fileId
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(
                repositoryIndexingService.getIndexedFileDetail(authenticated.getUserId(), id, fileId)
        );
    }

    private GitHubUserPrincipal requirePrincipal(GitHubUserPrincipal principal) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        return principal;
    }
}
