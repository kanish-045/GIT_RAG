package com.example.Git_RAG.exception;

/**
 * Thrown when a repository cannot answer RAG queries because it has not been indexed yet
 * or indexing is currently in progress / failed.
 */
public class RepositoryNotIndexedException extends RuntimeException {

    public RepositoryNotIndexedException(String message) {
        super(message);
    }
}
