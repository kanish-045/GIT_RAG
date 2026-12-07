package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.ApiMessageResponse;
import com.example.Git_RAG.dto.ConnectRepositoriesRequest;
import com.example.Git_RAG.dto.ConnectedRepositoryResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.ConnectedRepositoryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Endpoints for managing repositories connected to the authenticated user's workspace.
 */
@RestController
@RequestMapping("/api/connected-repositories")
public class ConnectedRepositoryController {

    private final ConnectedRepositoryService connectedRepositoryService;

    public ConnectedRepositoryController(ConnectedRepositoryService connectedRepositoryService) {
        this.connectedRepositoryService = connectedRepositoryService;
    }

    /**
     * Connects one or more verified GitHub repositories to the authenticated user's workspace.
     */
    @PostMapping
    public ResponseEntity<List<ConnectedRepositoryResponse>> connectRepositories(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @RequestBody(required = false) ConnectRepositoriesRequest request
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        List<Long> repoIds = request != null ? request.githubRepoIds() : null;

        List<ConnectedRepositoryResponse> created = connectedRepositoryService.connectRepositories(
                authenticated.getUserId(),
                authenticated.getGithubId(),
                repoIds
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Lists all repositories currently connected to the authenticated user's workspace.
     */
    @GetMapping
    public ResponseEntity<List<ConnectedRepositoryResponse>> getConnectedRepositories(
            @AuthenticationPrincipal GitHubUserPrincipal principal
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(connectedRepositoryService.getConnectedRepositories(authenticated.getUserId()));
    }

    /**
     * Retrieves a single connected repository owned by the authenticated user.
     */
    @GetMapping("/{id}")
    public ResponseEntity<ConnectedRepositoryResponse> getConnectedRepository(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(
                connectedRepositoryService.getConnectedRepository(authenticated.getUserId(), id)
        );
    }

    /**
     * Removes a connected repository from the user's local workspace without deleting anything on GitHub.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiMessageResponse> disconnectRepository(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long id
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        connectedRepositoryService.disconnectRepository(authenticated.getUserId(), id);
        return ResponseEntity.ok(new ApiMessageResponse("Repository removed from workspace.", Instant.now()));
    }

    private GitHubUserPrincipal requirePrincipal(GitHubUserPrincipal principal) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        return principal;
    }
}
