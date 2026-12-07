package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.ConnectedRepositoryResponse;
import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.DuplicateResourceException;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.ConversationMessageRepository;
import com.example.Git_RAG.repository.ConversationRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Manages persistence, ownership enforcement, and lifecycle state of user-connected GitHub repositories.
 */
@Service
public class ConnectedRepositoryService {

    private final ConnectedRepositoryRepository connectedRepositoryRepository;
    private final IndexedFileRepository indexedFileRepository;
    private final ConversationMessageRepository conversationMessageRepository;
    private final ConversationRepository conversationRepository;
    private final UserRepository userRepository;
    private final GitHubService gitHubService;

    public ConnectedRepositoryService(
            ConnectedRepositoryRepository connectedRepositoryRepository,
            IndexedFileRepository indexedFileRepository,
            ConversationMessageRepository conversationMessageRepository,
            ConversationRepository conversationRepository,
            UserRepository userRepository,
            GitHubService gitHubService
    ) {
        this.connectedRepositoryRepository = connectedRepositoryRepository;
        this.indexedFileRepository = indexedFileRepository;
        this.conversationMessageRepository = conversationMessageRepository;
        this.conversationRepository = conversationRepository;
        this.userRepository = userRepository;
        this.gitHubService = gitHubService;
    }

    /**
     * Verifies GitHub repository ownership/access for the authenticated user and persists new workspace records.
     */
    @Transactional
    public List<ConnectedRepositoryResponse> connectRepositories(
            Long userId,
            Long authenticatedGithubId,
            List<Long> rawGithubRepoIds
    ) {
        Set<Long> uniqueRepoIds = validateAndDeduplicateIds(rawGithubRepoIds);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Authenticated user record not found."));

        List<ConnectedRepository> toSave = new ArrayList<>(uniqueRepoIds.size());
        for (Long githubRepoId : uniqueRepoIds) {
            if (connectedRepositoryRepository.existsByUserIdAndGithubRepoId(userId, githubRepoId)) {
                throw new DuplicateResourceException(
                        "GitHub repository " + githubRepoId + " is already connected to your workspace."
                );
            }

            GitHubRepositoryResponse verifiedRepo = gitHubService.getVerifiedRepositoryById(
                    userId,
                    authenticatedGithubId,
                    githubRepoId
            );

            ConnectedRepository entity = ConnectedRepository.builder()
                    .user(user)
                    .githubRepoId(verifiedRepo.id())
                    .name(verifiedRepo.name())
                    .fullName(verifiedRepo.fullName())
                    .description(verifiedRepo.description())
                    .htmlUrl(verifiedRepo.htmlUrl())
                    .defaultBranch(verifiedRepo.defaultBranch())
                    .visibility(verifiedRepo.isPrivate() ? RepositoryVisibility.PRIVATE : RepositoryVisibility.PUBLIC)
                    .language(verifiedRepo.language())
                    .githubUpdatedAt(verifiedRepo.updatedAt())
                    .indexingStatus(IndexingStatus.NOT_INDEXED)
                    .build();

            toSave.add(entity);
        }

        return connectedRepositoryRepository.saveAll(toSave).stream()
                .map(repo -> toResponse(repo, 0L))
                .toList();
    }

    /**
     * Lists all repositories connected to the authenticated user's workspace.
     */
    @Transactional(readOnly = true)
    public List<ConnectedRepositoryResponse> getConnectedRepositories(Long userId) {
        return connectedRepositoryRepository.findAllByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(repo -> toResponse(repo, indexedFileRepository.countByConnectedRepositoryId(repo.getId())))
                .toList();
    }

    /**
     * Retrieves a single connected repository owned by the authenticated user.
     */
    @Transactional(readOnly = true)
    public ConnectedRepositoryResponse getConnectedRepository(Long userId, Long connectedRepositoryId) {
        ConnectedRepository entity = findOwnedRepository(userId, connectedRepositoryId);
        long fileCount = indexedFileRepository.countByConnectedRepositoryId(entity.getId());
        return toResponse(entity, fileCount);
    }

    /**
     * Removes a repository, its conversations, and its locally indexed files from the user's workspace without modifying GitHub.
     */
    @Transactional
    public void disconnectRepository(Long userId, Long connectedRepositoryId) {
        ConnectedRepository entity = findOwnedRepository(userId, connectedRepositoryId);
        if (entity.getIndexingStatus() == IndexingStatus.INDEXING) {
            throw new DuplicateResourceException(
                    "Cannot remove repository while indexing is currently in progress."
            );
        }
        conversationMessageRepository.deleteAllByConnectedRepositoryId(entity.getId());
        conversationRepository.deleteAllByConnectedRepositoryId(entity.getId());
        indexedFileRepository.deleteAllByConnectedRepositoryId(entity.getId());
        connectedRepositoryRepository.delete(entity);
    }

    /**
     * Resolves a connected repository and enforces ownership for the authenticated user.
     */
    @Transactional(readOnly = true)
    public ConnectedRepository findOwnedRepository(Long userId, Long connectedRepositoryId) {
        ConnectedRepository entity = connectedRepositoryRepository.findById(connectedRepositoryId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Connected repository with id " + connectedRepositoryId + " was not found."
                ));

        if (!entity.getUser().getId().equals(userId)) {
            throw new ForbiddenException("You do not have permission to access this connected repository.");
        }
        return entity;
    }

    private Set<Long> validateAndDeduplicateIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new IllegalArgumentException("At least one githubRepoIds entry must be provided.");
        }
        Set<Long> uniqueIds = new LinkedHashSet<>();
        for (Long id : rawIds) {
            if (id == null || id <= 0) {
                throw new IllegalArgumentException("All githubRepoIds must be positive numbers.");
            }
            uniqueIds.add(id);
        }
        return uniqueIds;
    }

    public ConnectedRepositoryResponse toResponse(ConnectedRepository entity, long indexedFileCount) {
        return new ConnectedRepositoryResponse(
                entity.getId(),
                entity.getGithubRepoId(),
                entity.getName(),
                entity.getFullName(),
                entity.getDescription(),
                entity.getHtmlUrl(),
                entity.getDefaultBranch(),
                entity.getVisibility(),
                entity.getLanguage(),
                entity.getGithubUpdatedAt(),
                entity.getIndexingStatus(),
                entity.getLastIndexedCommitSha(),
                entity.getIndexingError(),
                entity.getLastIndexedAt(),
                indexedFileCount,
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
