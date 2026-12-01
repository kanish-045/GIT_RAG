package com.example.Git_RAG.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when a GitHub REST API request fails or the user's GitHub token is invalid.
 */
public class GitHubApiException extends RuntimeException {

    private final HttpStatus status;

    public GitHubApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public GitHubApiException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
