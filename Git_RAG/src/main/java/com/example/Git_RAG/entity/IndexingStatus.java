package com.example.Git_RAG.entity;

/**
 * Tracks RAG indexing lifecycle state for a connected repository.
 */
public enum IndexingStatus {
    NOT_INDEXED,
    INDEXING,
    INDEXED,
    FAILED
}
