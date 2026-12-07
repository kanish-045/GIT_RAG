package com.example.Git_RAG.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for local Ollama embedding generation.
 */
@Component
@ConfigurationProperties(prefix = "app.ollama")
@Getter
@Setter
public class OllamaProperties {

    private String baseUrl = "http://localhost:11434";

    private String embeddingModel = "nomic-embed-text";

    private int expectedDimensions = 768;

    private int batchSize = 16;

    private int connectTimeoutMs = 5000;

    private int readTimeoutMs = 60000;

    private int maxConcurrentRequests = 1;

    private int modelContextTokens = 2048;

    private int safetyMarginTokens = 256;

    private int maxContextSplitDepth = 4;
}
