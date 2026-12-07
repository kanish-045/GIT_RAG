package com.example.Git_RAG.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configurable parameters for AST-based and fallback line-based code chunking.
 */
@Component
@ConfigurationProperties(prefix = "app.chunking")
@Getter
@Setter
public class ChunkingProperties {

    /**
     * Maximum character length allowed per chunk before line-based splitting is applied.
     */
    private int maxChunkChars = 2500;

    /**
     * Maximum number of lines per chunk in fallback line-window chunking.
     */
    private int fallbackMaxLines = 80;

    /**
     * Number of overlapping lines between consecutive fallback chunks.
     */
    private int fallbackOverlapLines = 15;

    /**
     * Maximum number of import statements included in the shared file context header.
     */
    private int maxImportLines = 25;
}
