package com.example.Git_RAG.exception;

/**
 * Thrown when local embedding generation fails or returns an invalid vector payload.
 */
public class EmbeddingException extends RuntimeException {

    private final boolean contextLengthExceeded;
    private final boolean timeout;

    public EmbeddingException(String message) {
        this(message, false, false, null);
    }

    public EmbeddingException(String message, Throwable cause) {
        this(message, false, false, cause);
    }

    public EmbeddingException(String message, boolean contextLengthExceeded, Throwable cause) {
        this(message, contextLengthExceeded, false, cause);
    }

    public EmbeddingException(String message, boolean contextLengthExceeded, boolean timeout, Throwable cause) {
        super(message, cause);
        this.contextLengthExceeded = contextLengthExceeded;
        this.timeout = timeout;
    }

    public boolean isContextLengthExceeded() {
        return contextLengthExceeded;
    }

    public boolean isTimeout() {
        return timeout;
    }
}
