package com.example.Git_RAG.exception;

/**
 * Thrown when attempting to create a resource that already exists for the user.
 */
public class DuplicateResourceException extends RuntimeException {

    public DuplicateResourceException(String message) {
        super(message);
    }
}
