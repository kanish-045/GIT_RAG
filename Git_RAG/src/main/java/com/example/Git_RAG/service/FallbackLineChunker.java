package com.example.Git_RAG.service;

import com.example.Git_RAG.config.ChunkingProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Line-based sliding-window chunker used for unsupported languages, syntax-error fallbacks,
 * and splitting oversized AST chunks cleanly on line boundaries.
 */
@Service
public class FallbackLineChunker {

    private final ChunkingProperties properties;

    public FallbackLineChunker(ChunkingProperties properties) {
        this.properties = properties;
    }

    /**
     * Splits an entire source file into overlapping line-window chunks.
     */
    public List<CodeChunkCandidate> chunkFile(
            String filePath,
            String language,
            String githubBlobSha,
            String content
    ) {
        if (content == null || content.isBlank()) {
            return List.of();
        }

        List<String> lines = splitLinesPreservingEmpty(content);
        int maxLines = Math.max(1, properties.getFallbackMaxLines());
        int overlap = Math.min(Math.max(0, properties.getFallbackOverlapLines()), maxLines - 1);
        int maxChars = Math.max(200, properties.getMaxChunkChars());

        String symbolName = extractFileName(filePath);
        List<CodeChunkCandidate> result = new ArrayList<>();

        int startIdx = 0;
        int chunkIndex = 0;
        while (startIdx < lines.size()) {
            int endIdx = Math.min(lines.size(), startIdx + maxLines);
            String joined = joinWithCharLimit(lines, startIdx, endIdx, maxChars);

            // Recompute actual line count included when char limit triggered early
            int actualLineCount = countLinesInChunk(lines, startIdx, endIdx, maxChars);
            int actualEndIdx = startIdx + actualLineCount;

            result.add(new CodeChunkCandidate(
                    filePath,
                    "FALLBACK_BLOCK",
                    symbolName,
                    startIdx + 1,
                    actualEndIdx,
                    joined,
                    chunkIndex++,
                    language,
                    githubBlobSha
            ));

            if (actualEndIdx >= lines.size()) {
                break;
            }
            int nextStart = Math.max(startIdx + 1, actualEndIdx - overlap);
            startIdx = nextStart;
        }

        return result;
    }

    /**
     * Splits an oversized AST block (such as a large method) on line boundaries while keeping
     * its semantic metadata and optional context prefix.
     */
    public List<CodeChunkCandidate> splitOversizedBody(
            String filePath,
            String chunkType,
            String symbolName,
            int baseStartLine,
            String contextPrefix,
            String bodyText,
            String language,
            String githubBlobSha
    ) {
        if (bodyText == null || bodyText.isBlank()) {
            return List.of();
        }

        List<String> lines = splitLinesPreservingEmpty(bodyText);
        String normalizedPrefix = (contextPrefix != null && !contextPrefix.isBlank())
                ? contextPrefix.stripTrailing() + "\n\n"
                : "";
        int maxChars = Math.max(200, properties.getMaxChunkChars());
        int availableChars = Math.max(150, maxChars - normalizedPrefix.length());
        int overlap = Math.min(Math.max(0, properties.getFallbackOverlapLines()), Math.max(0, lines.size() - 1));

        List<CodeChunkCandidate> parts = new ArrayList<>();
        int startIdx = 0;
        while (startIdx < lines.size()) {
            int lineCount = countLinesInChunk(lines, startIdx, lines.size(), availableChars);
            int endIdx = startIdx + lineCount;

            String slice = String.join("\n", lines.subList(startIdx, endIdx));
            String fullContent = normalizedPrefix + slice;

            parts.add(new CodeChunkCandidate(
                    filePath,
                    chunkType,
                    symbolName,
                    baseStartLine + startIdx,
                    baseStartLine + endIdx - 1,
                    fullContent,
                    0,
                    language,
                    githubBlobSha
            ));

            if (endIdx >= lines.size()) {
                break;
            }
            int effectiveOverlap = Math.min(overlap, Math.max(0, lineCount - 1));
            startIdx = Math.max(startIdx + 1, endIdx - effectiveOverlap);
        }
        return parts;
    }

    private List<String> splitLinesPreservingEmpty(String text) {
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        return Arrays.asList(normalized.split("\n", -1));
    }

    private int countLinesInChunk(List<String> lines, int startIdx, int limitIdx, int maxChars) {
        int currentChars = 0;
        int count = 0;
        for (int i = startIdx; i < limitIdx; i++) {
            int lineLen = lines.get(i).length() + (count > 0 ? 1 : 0);
            if (count > 0 && currentChars + lineLen > maxChars) {
                break;
            }
            currentChars += lineLen;
            count++;
        }
        return Math.max(1, count);
    }

    private String joinWithCharLimit(List<String> lines, int startIdx, int limitIdx, int maxChars) {
        int count = countLinesInChunk(lines, startIdx, limitIdx, maxChars);
        return String.join("\n", lines.subList(startIdx, startIdx + count));
    }

    private String extractFileName(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return "unknown";
        }
        int slash = filePath.lastIndexOf('/');
        return slash >= 0 ? filePath.substring(slash + 1) : filePath;
    }
}
