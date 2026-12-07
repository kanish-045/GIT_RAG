package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import org.springframework.stereotype.Component;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;

/**
 * Coordinates shared local Ollama execution capacity across embedding and chat requests
 * so low-RAM / 4 GB VRAM environments do not overload local inference.
 */
@Component
public class OllamaConcurrencyGate {

    private final Semaphore semaphore;

    public OllamaConcurrencyGate(OllamaProperties properties) {
        int permits = properties != null ? Math.max(1, properties.getMaxConcurrentRequests()) : 1;
        this.semaphore = new Semaphore(permits, true);
    }

    public void acquire() throws InterruptedException {
        semaphore.acquire();
    }

    public void release() {
        semaphore.release();
    }

    static boolean isTimeoutCause(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 16) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException
                    || current instanceof TimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("timed out") || lower.contains("read timeout") || lower.contains("connect timeout")) {
                    return true;
                }
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }
}
