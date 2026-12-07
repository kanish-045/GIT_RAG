package com.example.Git_RAG.exception;

/**
 * Thrown when local Ollama answer generation fails, times out, or returns a malformed payload.
 */
public class OllamaGenerationException extends RuntimeException {

    private final boolean timeout;

    public OllamaGenerationException(String message) {
        this(message, false, null);
    }

    public OllamaGenerationException(String message, Throwable cause) {
        this(message, false, cause);
    }

    public OllamaGenerationException(String message, boolean timeout, Throwable cause) {
        super(message, cause);
        this.timeout = timeout;
    }

    public boolean isTimeout() {
        return timeout;
    }
}
