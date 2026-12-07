package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.ApiMessageResponse;
import com.example.Git_RAG.dto.AskRepositoryRequest;
import com.example.Git_RAG.dto.ConversationDetailResponse;
import com.example.Git_RAG.dto.ConversationSummaryResponse;
import com.example.Git_RAG.dto.CreateConversationRequest;
import com.example.Git_RAG.dto.SendConversationMessageResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.ConversationService;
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
 * Endpoints for managing repository-scoped multi-turn RAG conversations and sending follow-up questions.
 */
@RestController
@RequestMapping("/api/connected-repositories/{repositoryId}/conversations")
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /**
     * Creates a new conversation scoped to the authenticated user and owned connected repository.
     */
    @PostMapping
    public ResponseEntity<ConversationSummaryResponse> createConversation(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long repositoryId,
            @RequestBody(required = false) CreateConversationRequest request
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        ConversationSummaryResponse created =
                conversationService.createConversation(authenticated.getUserId(), repositoryId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Lists conversations owned by the authenticated user for the given connected repository.
     */
    @GetMapping
    public ResponseEntity<List<ConversationSummaryResponse>> listConversations(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long repositoryId
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(
                conversationService.listConversations(authenticated.getUserId(), repositoryId)
        );
    }

    /**
     * Retrieves an owned conversation together with its chronologically ordered messages.
     */
    @GetMapping("/{conversationId}")
    public ResponseEntity<ConversationDetailResponse> getConversation(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long repositoryId,
            @PathVariable Long conversationId
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        return ResponseEntity.ok(
                conversationService.getConversation(authenticated.getUserId(), repositoryId, conversationId)
        );
    }

    /**
     * Deletes an owned conversation and its messages within the scoped repository.
     */
    @DeleteMapping("/{conversationId}")
    public ResponseEntity<ApiMessageResponse> deleteConversation(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long repositoryId,
            @PathVariable Long conversationId
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        conversationService.deleteConversation(authenticated.getUserId(), repositoryId, conversationId);
        return ResponseEntity.ok(new ApiMessageResponse("Conversation deleted.", Instant.now()));
    }

    /**
     * Sends a follow-up question in an existing conversation, using bounded history and fresh code retrieval.
     */
    @PostMapping("/{conversationId}/messages")
    public ResponseEntity<SendConversationMessageResponse> sendMessage(
            @AuthenticationPrincipal GitHubUserPrincipal principal,
            @PathVariable Long repositoryId,
            @PathVariable Long conversationId,
            @RequestBody(required = false) AskRepositoryRequest request
    ) {
        GitHubUserPrincipal authenticated = requirePrincipal(principal);
        SendConversationMessageResponse response = conversationService.sendMessage(
                authenticated.getUserId(),
                repositoryId,
                conversationId,
                request
        );
        return ResponseEntity.ok(response);
    }

    private GitHubUserPrincipal requirePrincipal(GitHubUserPrincipal principal) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        return principal;
    }
}
