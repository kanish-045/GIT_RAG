package com.example.Git_RAG.service;

import com.example.Git_RAG.config.IndexingProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexedFile;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.exception.EmbeddingException;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.CodeChunkStore;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Executes repository tree extraction, filtering, AST chunking, local Ollama embedding generation,
 * and short per-file transactional persistence in the background.
 */
@Service
public class RepositoryIndexingWorker {

    private static final Logger log = LoggerFactory.getLogger(RepositoryIndexingWorker.class);
    private static final int MAX_ERROR_LENGTH = 900;

    private final ConnectedRepositoryRepository connectedRepositoryRepository;
    private final IndexedFileRepository indexedFileRepository;
    private final CodeChunkStore codeChunkStore;
    private final GitHubService gitHubService;
    private final RepositoryFileFilter fileFilter;
    private final CodeChunkingService codeChunkingService;
    private final OllamaEmbeddingClient ollamaEmbeddingClient;
    private final EmbeddingService embeddingService;
    private final IndexingProperties indexingProperties;
    private final IndexingProgressTracker progressTracker;
    private final TransactionTemplate transactionTemplate;

    public RepositoryIndexingWorker(
            ConnectedRepositoryRepository connectedRepositoryRepository,
            IndexedFileRepository indexedFileRepository,
            CodeChunkStore codeChunkStore,
            GitHubService gitHubService,
            RepositoryFileFilter fileFilter,
            CodeChunkingService codeChunkingService,
            OllamaEmbeddingClient ollamaEmbeddingClient,
            EmbeddingService embeddingService,
            IndexingProperties indexingProperties,
            IndexingProgressTracker progressTracker,
            PlatformTransactionManager transactionManager
    ) {
        this.connectedRepositoryRepository = connectedRepositoryRepository;
        this.indexedFileRepository = indexedFileRepository;
        this.codeChunkStore = codeChunkStore;
        this.gitHubService = gitHubService;
        this.fileFilter = fileFilter;
        this.codeChunkingService = codeChunkingService;
        this.ollamaEmbeddingClient = ollamaEmbeddingClient;
        this.embeddingService = embeddingService;
        this.indexingProperties = indexingProperties;
        this.progressTracker = progressTracker;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Async("indexingTaskExecutor")
    public CompletableFuture<Void> runIndexingJob(Long connectedRepositoryId, Long userId) {
        executeIndexing(connectedRepositoryId, userId);
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Synchronous core indexing routine invoked asynchronously in production and directly in tests.
     */
    public void executeIndexing(Long connectedRepositoryId, Long userId) {
        try {
            ConnectedRepository repo = connectedRepositoryRepository.findByIdAndUserId(connectedRepositoryId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Connected repository " + connectedRepositoryId + " was not found for user."
                    ));

            progressTracker.updateStage(connectedRepositoryId, "CHECKING_OLLAMA", 0, 0, 0);
            ollamaEmbeddingClient.ensureModelAvailable();

            progressTracker.updateStage(connectedRepositoryId, "FETCHING_TREE", 0, 0, 0);
            GitHubService.RepositoryTreeSnapshot treeSnapshot = gitHubService.fetchRepositoryTree(
                    userId,
                    repo.getFullName(),
                    repo.getDefaultBranch()
            );

            List<FilteredBlob> candidates = selectSupportedBlobs(treeSnapshot.blobs());
            ExistingFileSnapshot existingSnapshot = loadExistingFiles(connectedRepositoryId);
            Set<Long> fileIdsWithChunks = codeChunkStore.findFileIdsWithChunksForRepository(connectedRepositoryId);

            int totalFiles = candidates.size();
            int processed = 0;
            int skippedUnchanged = 0;
            int persistedFiles = 0;

            progressTracker.updateStage(connectedRepositoryId, "EXTRACTING_AND_EMBEDDING", totalFiles, 0, 0);

            Set<String> retainedPaths = new LinkedHashSet<>();

            for (FilteredBlob candidate : candidates) {
                String path = candidate.blob().path();
                String blobSha = candidate.blob().sha();
                IndexedFile existing = existingSnapshot.byPath().get(path);

                boolean sameBlobAndContent = existing != null
                        && blobSha.equals(existing.getGithubBlobSha())
                        && existing.getContent() != null;

                if (sameBlobAndContent && fileIdsWithChunks.contains(existing.getId())) {
                    retainedPaths.add(path);
                    updateMetadataIfChanged(existing, candidate);
                    skippedUnchanged++;
                    persistedFiles++;
                    processed++;
                    progressTracker.updateStage(
                            connectedRepositoryId,
                            "EXTRACTING_AND_EMBEDDING",
                            totalFiles,
                            processed,
                            skippedUnchanged
                    );
                    continue;
                }

                String sourceContent;
                if (sameBlobAndContent) {
                    // Phase 1 backfill: blob content already exists locally without code_chunks
                    sourceContent = existing.getContent();
                } else {
                    Optional<String> fetched = gitHubService.fetchTextBlobContent(
                            userId,
                            repo.getFullName(),
                            blobSha
                    );
                    if (fetched.isEmpty()) {
                        processed++;
                        progressTracker.updateStage(
                                connectedRepositoryId,
                                "EXTRACTING_AND_EMBEDDING",
                                totalFiles,
                                processed,
                                skippedUnchanged
                        );
                        continue;
                    }
                    sourceContent = fetched.get();
                }

                List<CodeChunkCandidate> rawChunks = codeChunkingService.chunkSource(
                        path,
                        candidate.decision().language(),
                        blobSha,
                        sourceContent
                );
                List<EmbeddedCodeChunk> embeddedChunks = embeddingService.embedChunks(rawChunks);

                persistSingleFileWithChunks(
                        connectedRepositoryId,
                        userId,
                        existing != null ? existing.getId() : null,
                        path,
                        candidate,
                        blobSha,
                        sourceContent,
                        embeddedChunks
                );

                retainedPaths.add(path);
                persistedFiles++;
                processed++;
                progressTracker.updateStage(
                        connectedRepositoryId,
                        "EXTRACTING_AND_EMBEDDING",
                        totalFiles,
                        processed,
                        skippedUnchanged
                );
            }

            List<IndexedFile> obsoleteFiles = new ArrayList<>(existingSnapshot.duplicates());
            for (IndexedFile existing : existingSnapshot.byPath().values()) {
                if (!retainedPaths.contains(existing.getFilePath())) {
                    obsoleteFiles.add(existing);
                }
            }

            progressTracker.updateStage(
                    connectedRepositoryId,
                    "FINALIZING",
                    totalFiles,
                    processed,
                    skippedUnchanged
            );

            finalizeRepositoryIndexing(
                    connectedRepositoryId,
                    userId,
                    treeSnapshot.commitSha(),
                    obsoleteFiles
            );

            progressTracker.updateStage(
                    connectedRepositoryId,
                    "COMPLETED",
                    persistedFiles,
                    persistedFiles,
                    skippedUnchanged
            );

            log.info(
                    "Indexed repository {} (id={}) at commit {}: {} files persisted ({} unchanged skipped)",
                    repo.getFullName(),
                    connectedRepositoryId,
                    treeSnapshot.commitSha(),
                    persistedFiles,
                    skippedUnchanged
            );
        } catch (Exception ex) {
            String safeMessage = sanitizeErrorMessage(ex);
            log.warn("Indexing failed for connectedRepositoryId={}: {}", connectedRepositoryId, safeMessage);
            markFailed(connectedRepositoryId, userId, safeMessage);
            progressTracker.updateStage(connectedRepositoryId, "FAILED", 0, 0, 0);
        }
    }

    private List<FilteredBlob> selectSupportedBlobs(List<GitHubService.GitTreeBlob> blobs) {
        int maxFiles = Math.max(1, indexingProperties.getMaxFilesPerRepository());
        List<FilteredBlob> selected = new ArrayList<>();
        for (GitHubService.GitTreeBlob blob : blobs) {
            RepositoryFileFilter.FilterDecision decision = fileFilter.evaluate(blob.path(), blob.size());
            if (decision.supported()) {
                selected.add(new FilteredBlob(blob, decision));
                if (selected.size() >= maxFiles) {
                    break;
                }
            }
        }
        return selected;
    }

    private ExistingFileSnapshot loadExistingFiles(Long connectedRepositoryId) {
        List<IndexedFile> existing = indexedFileRepository
                .findAllByConnectedRepositoryIdOrderByFilePathAsc(connectedRepositoryId);
        Map<String, IndexedFile> byPath = new LinkedHashMap<>(existing.size());
        List<IndexedFile> duplicates = new ArrayList<>();

        for (IndexedFile file : existing) {
            IndexedFile previous = byPath.putIfAbsent(file.getFilePath(), file);
            if (previous != null) {
                duplicates.add(file);
            }
        }
        return new ExistingFileSnapshot(byPath, duplicates);
    }

    private void updateMetadataIfChanged(IndexedFile existing, FilteredBlob candidate) {
        boolean needsUpdate = !Objects.equals(existing.getFileName(), candidate.decision().fileName())
                || !Objects.equals(existing.getFileExtension(), candidate.decision().fileExtension())
                || !Objects.equals(existing.getFileSize(), candidate.blob().size())
                || !Objects.equals(existing.getLanguage(), candidate.decision().language());
        if (!needsUpdate) {
            return;
        }
        transactionTemplate.executeWithoutResult(status ->
                indexedFileRepository.findById(existing.getId()).ifPresent(managed -> {
                    managed.setFileName(candidate.decision().fileName());
                    managed.setFileExtension(candidate.decision().fileExtension());
                    managed.setFileSize(candidate.blob().size());
                    managed.setLanguage(candidate.decision().language());
                    indexedFileRepository.save(managed);
                })
        );
    }

    private void persistSingleFileWithChunks(
            Long connectedRepositoryId,
            Long userId,
            Long existingFileId,
            String filePath,
            FilteredBlob candidate,
            String blobSha,
            String content,
            List<EmbeddedCodeChunk> embeddedChunks
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            ConnectedRepository managedRepo = connectedRepositoryRepository
                    .findByIdAndUserId(connectedRepositoryId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Connected repository " + connectedRepositoryId + " no longer exists."
                    ));

            IndexedFile fileEntity = existingFileId != null
                    ? indexedFileRepository.findById(existingFileId).orElseGet(IndexedFile::new)
                    : new IndexedFile();

            fileEntity.setConnectedRepository(managedRepo);
            fileEntity.setFilePath(filePath);
            fileEntity.setFileName(candidate.decision().fileName());
            fileEntity.setFileExtension(candidate.decision().fileExtension());
            fileEntity.setFileSize(candidate.blob().size());
            fileEntity.setGithubBlobSha(blobSha);
            fileEntity.setLanguage(candidate.decision().language());
            fileEntity.setContent(content);

            IndexedFile savedFile = indexedFileRepository.saveAndFlush(fileEntity);
            codeChunkStore.replaceChunksForFile(savedFile.getId(), embeddedChunks);
        });
    }

    private void finalizeRepositoryIndexing(
            Long connectedRepositoryId,
            Long userId,
            String commitSha,
            List<IndexedFile> obsoleteFiles
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            ConnectedRepository managedRepo = connectedRepositoryRepository
                    .findByIdAndUserId(connectedRepositoryId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Connected repository " + connectedRepositoryId + " no longer exists."
                    ));

            if (!obsoleteFiles.isEmpty()) {
                indexedFileRepository.deleteAllInBatch(obsoleteFiles);
                indexedFileRepository.flush();
            }

            managedRepo.setIndexingStatus(IndexingStatus.INDEXED);
            managedRepo.setLastIndexedCommitSha(commitSha);
            managedRepo.setIndexingError(null);
            managedRepo.setLastIndexedAt(Instant.now());
            connectedRepositoryRepository.save(managedRepo);
        });
    }

    private void markFailed(Long connectedRepositoryId, Long userId, String safeMessage) {
        transactionTemplate.executeWithoutResult(status ->
                connectedRepositoryRepository.findByIdAndUserId(connectedRepositoryId, userId)
                        .ifPresent(repo -> {
                            repo.setIndexingStatus(IndexingStatus.FAILED);
                            repo.setIndexingError(safeMessage);
                            connectedRepositoryRepository.save(repo);
                        })
        );
    }

    private String sanitizeErrorMessage(Exception ex) {
        String raw;
        if (ex instanceof GitHubApiException
                || ex instanceof EmbeddingException
                || ex instanceof ResourceNotFoundException
                || ex instanceof IllegalArgumentException) {
            raw = ex.getMessage();
        } else {
            raw = "Repository indexing failed unexpectedly. Please retry.";
        }
        if (raw == null || raw.isBlank()) {
            return "Repository indexing failed.";
        }
        String sanitized = raw.replaceAll("gh[a-zA-Z]_[A-Za-z0-9_]+", "[REDACTED]");
        return sanitized.length() > MAX_ERROR_LENGTH
                ? sanitized.substring(0, MAX_ERROR_LENGTH)
                : sanitized;
    }

    private record FilteredBlob(GitHubService.GitTreeBlob blob, RepositoryFileFilter.FilterDecision decision) {
    }

    private record ExistingFileSnapshot(Map<String, IndexedFile> byPath, List<IndexedFile> duplicates) {
    }
}
