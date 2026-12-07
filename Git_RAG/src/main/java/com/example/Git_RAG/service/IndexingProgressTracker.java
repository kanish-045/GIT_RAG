package com.example.Git_RAG.service;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks live in-memory progress for background repository indexing jobs.
 */
@Component
public class IndexingProgressTracker {

    private final ConcurrentHashMap<Long, ProgressSnapshot> progressMap = new ConcurrentHashMap<>();

    public void markQueued(Long connectedRepositoryId) {
        progressMap.put(connectedRepositoryId, new ProgressSnapshot("QUEUED", 0, 0, 0));
    }

    public void updateStage(Long connectedRepositoryId, String stage, int totalFiles, int processedFiles, int skipped) {
        progressMap.put(connectedRepositoryId, new ProgressSnapshot(stage, totalFiles, processedFiles, skipped));
    }

    public Optional<ProgressSnapshot> getProgress(Long connectedRepositoryId) {
        return Optional.ofNullable(progressMap.get(connectedRepositoryId));
    }

    public void clear(Long connectedRepositoryId) {
        progressMap.remove(connectedRepositoryId);
    }

    public record ProgressSnapshot(
            String stage,
            int totalFiles,
            int processedFiles,
            int skippedUnchangedFiles
    ) {
    }
}
