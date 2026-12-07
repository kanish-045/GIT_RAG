package com.example.Git_RAG.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for Phase 3 RAG retrieval and local Ollama answer generation.
 */
@Component
@ConfigurationProperties(prefix = "app.rag")
@Getter
@Setter
public class RagProperties {

    private String chatModel = "qwen2.5-coder:1.5b";

    private int topK = 5;

    private int maxTopK = 10;

    private double minSimilarity = 0.25;

    private int maxContextChars = 9000;

    private int maxQuestionChars = 2000;

    private int chatNumCtx = 4096;

    private int chatNumPredict = 512;

    private double chatTemperature = 0.1;

    private int chatReadTimeoutMs = 90000;

    private int maxHistoryMessages = 4;

    private int maxHistoryChars = 1500;

    private int maxRetrievalEnrichmentChars = 600;

    private int maxPromptTokens = 3300;
}
