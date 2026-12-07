package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.IndexedFileDetailResponse;
import com.example.Git_RAG.dto.IndexedFileSummaryResponse;
import com.example.Git_RAG.dto.IndexingStatusResponse;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexedFile;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.exception.DuplicateResourceException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;

/**
 * Coordinates authorization, duplicate-job prevention, status reporting, and indexed file retrieval.
 */
@Service
public class RepositoryIndexingService {

    private final ConnectedRepositoryService connectedRepositoryService;
    private final ConnectedRepositoryRepository connectedRepositoryRepository;
    private final IndexedFileRepository indexedFileRepository;
    private final RepositoryIndexingWorker indexingWorker;
    private final IndexingProgressTracker progressTracker;
    private final TransactionTemplate transactionTemplate;

    public RepositoryIndexingService(
            ConnectedRepositoryService connectedRepositoryService,
            ConnectedRepositoryRepository connectedRepositoryRepository,
            IndexedFileRepository indexedFileRepository,
            RepositoryIndexingWorker indexingWorker,
            IndexingProgressTracker progressTracker,
            PlatformTransactionManager transactionManager
    ) {
        this.connectedRepositoryService = connectedRepositoryService;
        this.connectedRepositoryRepository = connectedRepositoryRepository;
        this.indexedFileRepository = indexedFileRepository;
        this.indexingWorker = indexingWorker;
        this.progressTracker = progressTracker;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Validates ownership, claims the repository indexing lock, and dispatches an async indexing job.
     */
    public IndexingStatusResponse startIndexing(Long userId, Long connectedRepositoryId) {
        // Verify existence and ownership first (throws 404 or 403).
        connectedRepositoryService.findOwnedRepository(userId, connectedRepositoryId);

        Integer updatedRows = transactionTemplate.execute(status ->
                connectedRepositoryRepository.transitionToIndexingIfNotRunning(
                        connectedRepositoryId,
                        userId,
                        IndexingStatus.INDEXING
                )
        );

        if (updatedRows == null || updatedRows == 0) {
            throw new DuplicateResourceException("Indexing is already in progress for this repository.");
        }

        progressTracker.markQueued(connectedRepositoryId);
        indexingWorker.runIndexingJob(connectedRepositoryId, userId);

        return getIndexingStatus(userId, connectedRepositoryId);
    }

    /**
     * Returns persisted indexing state combined with live background progress if available.
     */
    @Transactional(readOnly = true)
    public IndexingStatusResponse getIndexingStatus(Long userId, Long connectedRepositoryId) {
        ConnectedRepository repo = connectedRepositoryService.findOwnedRepository(userId, connectedRepositoryId);
        long indexedFileCount = indexedFileRepository.countByConnectedRepositoryId(connectedRepositoryId);

        IndexingProgressTracker.ProgressSnapshot live = progressTracker.getProgress(connectedRepositoryId)
                .orElse(null);

        String stage = live != null
                ? live.stage()
                : defaultStageForStatus(repo.getIndexingStatus());
        int totalFiles = live != null ? live.totalFiles() : (int) indexedFileCount;
        int processedFiles = live != null ? live.processedFiles() : (int) indexedFileCount;
        int skippedUnchanged = live != null ? live.skippedUnchangedFiles() : 0;

        return new IndexingStatusResponse(
                repo.getId(),
                repo.getIndexingStatus(),
                stage,
                totalFiles,
                processedFiles,
                skippedUnchanged,
                indexedFileCount,
                repo.getLastIndexedCommitSha(),
                repo.getIndexingError(),
                repo.getLastIndexedAt()
        );
    }

    /**
     * Lists indexed file metadata for an owned repository, with optional search and language filters.
     */
    @Transactional(readOnly = true)
    public List<IndexedFileSummaryResponse> getIndexedFiles(
            Long userId,
            Long connectedRepositoryId,
            String search,
            String language
    ) {
        connectedRepositoryService.findOwnedRepository(userId, connectedRepositoryId);

        String normalizedSearch = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
        String normalizedLanguage = language != null ? language.trim().toLowerCase(Locale.ROOT) : "";

        return indexedFileRepository.findAllByConnectedRepositoryIdOrderByFilePathAsc(connectedRepositoryId).stream()
                .filter(file -> normalizedSearch.isEmpty()
                        || file.getFilePath().toLowerCase(Locale.ROOT).contains(normalizedSearch)
                        || file.getFileName().toLowerCase(Locale.ROOT).contains(normalizedSearch))
                .filter(file -> normalizedLanguage.isEmpty()
                        || file.getLanguage().toLowerCase(Locale.ROOT).equals(normalizedLanguage))
                .map(this::toSummaryResponse)
                .toList();
    }

    /**
     * Retrieves metadata and extracted source-code content for a single indexed file owned by the user.
     */
    @Transactional(readOnly = true)
    public IndexedFileDetailResponse getIndexedFileDetail(
            Long userId,
            Long connectedRepositoryId,
            Long fileId
    ) {
        connectedRepositoryService.findOwnedRepository(userId, connectedRepositoryId);

        IndexedFile file = indexedFileRepository.findByIdAndConnectedRepositoryId(fileId, connectedRepositoryId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Indexed file with id " + fileId + " was not found in repository " + connectedRepositoryId + "."
                ));

        return toDetailResponse(file);
    }

    private String defaultStageForStatus(IndexingStatus status) {
        return switch (status) {
            case NOT_INDEXED -> "NOT_STARTED";
            case INDEXING -> "INDEXING";
            case INDEXED -> "COMPLETED";
            case FAILED -> "FAILED";
        };
    }

    private IndexedFileSummaryResponse toSummaryResponse(IndexedFile file) {
        return new IndexedFileSummaryResponse(
                file.getId(),
                file.getConnectedRepository().getId(),
                file.getFilePath(),
                file.getFileName(),
                file.getFileExtension(),
                file.getFileSize(),
                file.getGithubBlobSha(),
                file.getLanguage(),
                file.getCreatedAt(),
                file.getUpdatedAt()
        );
    }

    private IndexedFileDetailResponse toDetailResponse(IndexedFile file) {
        return new IndexedFileDetailResponse(
                file.getId(),
                file.getConnectedRepository().getId(),
                file.getFilePath(),
                file.getFileName(),
                file.getFileExtension(),
                file.getFileSize(),
                file.getGithubBlobSha(),
                file.getLanguage(),
                file.getContent(),
                file.getCreatedAt(),
                file.getUpdatedAt()
        );
    }
}
