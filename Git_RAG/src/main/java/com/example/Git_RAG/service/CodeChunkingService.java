package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.entity.IndexedFile;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * Routes indexed source files to the appropriate AST or fallback line-based chunking strategy.
 */
@Service
public class CodeChunkingService {

    private final JavaTreeSitterChunker javaTreeSitterChunker;
    private final FallbackLineChunker fallbackLineChunker;

    public CodeChunkingService(
            JavaTreeSitterChunker javaTreeSitterChunker,
            FallbackLineChunker fallbackLineChunker
    ) {
        this.javaTreeSitterChunker = javaTreeSitterChunker;
        this.fallbackLineChunker = fallbackLineChunker;
    }

    /**
     * Extracts chunks from a persisted {@link IndexedFile}.
     */
    public List<CodeChunkCandidate> chunkFile(IndexedFile file) {
        if (file == null) {
            throw new IllegalArgumentException("IndexedFile must not be null.");
        }
        return chunkSource(
                file.getFilePath(),
                file.getLanguage(),
                file.getGithubBlobSha(),
                file.getContent()
        );
    }

    /**
     * Extracts chunks from raw source content using the language-appropriate strategy.
     */
    public List<CodeChunkCandidate> chunkSource(
            String filePath,
            String language,
            String githubBlobSha,
            String content
    ) {
        if (content == null || content.isBlank()) {
            return List.of();
        }

        if (isJavaSource(filePath, language)) {
            return javaTreeSitterChunker.chunk(filePath, githubBlobSha, content);
        }

        String effectiveLanguage = (language != null && !language.isBlank()) ? language : "Unknown";
        return fallbackLineChunker.chunkFile(filePath, effectiveLanguage, githubBlobSha, content);
    }

    private boolean isJavaSource(String filePath, String language) {
        if (language != null && "java".equalsIgnoreCase(language.trim())) {
            return true;
        }
        return filePath != null && filePath.toLowerCase(Locale.ROOT).endsWith(".java");
    }
}
