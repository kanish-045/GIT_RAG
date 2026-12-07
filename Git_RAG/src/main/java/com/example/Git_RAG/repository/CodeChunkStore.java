package com.example.Git_RAG.repository;

import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.dto.PersistedCodeChunk;
import com.example.Git_RAG.dto.RetrievedChunk;

import java.util.List;
import java.util.Set;

/**
 * Storage contract for persisted code chunks and pgvector embeddings.
 */
public interface CodeChunkStore {

    Set<Long> findFileIdsWithChunksForRepository(Long connectedRepositoryId);

    boolean hasChunksForRepository(Long connectedRepositoryId);

    void replaceChunksForFile(Long indexedFileId, List<EmbeddedCodeChunk> chunks);

    List<PersistedCodeChunk> findByIndexedFileId(Long indexedFileId);

    List<RetrievedChunk> findTopSimilarChunks(
            Long connectedRepositoryId,
            Long authenticatedUserId,
            float[] queryEmbedding,
            int topK
    );

    void deleteByIndexedFileId(Long indexedFileId);
}
