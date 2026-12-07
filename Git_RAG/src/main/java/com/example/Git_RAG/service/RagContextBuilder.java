package com.example.Git_RAG.service;

import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.RagSourceReference;
import com.example.Git_RAG.dto.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministically assembles bounded RAG prompt context and matching source citations
 * without silently truncating any individual retrieved code chunk.
 */
@Component
public class RagContextBuilder {

    private final RagProperties ragProperties;

    public RagContextBuilder(RagProperties ragProperties) {
        this.ragProperties = ragProperties;
    }

    /**
     * Builds the prompt context within {@code app.rag.max-context-chars}, including separators
     * and headers, and returns matching citations for only the chunks that fit verbatim.
     */
    public BuiltRagContext buildContext(List<RetrievedChunk> chunks) {
        return buildContext(chunks, ragProperties.getMaxContextChars());
    }

    /**
     * Builds prompt context bounded by {@code maxContextCharsLimit}, ensuring no individual chunk is truncated.
     */
    public BuiltRagContext buildContext(List<RetrievedChunk> chunks, int maxContextCharsLimit) {
        int maxContextChars = Math.max(0, Math.min(ragProperties.getMaxContextChars(), maxContextCharsLimit));
        if (chunks == null || chunks.isEmpty() || maxContextChars == 0) {
            return new BuiltRagContext("", List.of());
        }

        StringBuilder sb = new StringBuilder();
        List<RagSourceReference> references = new ArrayList<>();

        for (RetrievedChunk chunk : chunks) {
            if (chunk == null || chunk.content() == null || chunk.content().isBlank()) {
                continue;
            }

            int nextSourceIndex = references.size() + 1;
            String block = formatChunkBlock(nextSourceIndex, chunk);
            String separator = sb.isEmpty() ? "" : "\n\n";

            if (sb.length() + separator.length() + block.length() > maxContextChars) {
                continue;
            }

            sb.append(separator).append(block);
            references.add(new RagSourceReference(
                    nextSourceIndex,
                    chunk.chunkId(),
                    chunk.indexedFileId(),
                    chunk.filePath(),
                    chunk.language(),
                    chunk.chunkIndex(),
                    chunk.startLine(),
                    chunk.endLine(),
                    chunk.similarity()
            ));
        }

        return new BuiltRagContext(sb.toString(), List.copyOf(references));
    }

    private String formatChunkBlock(int sourceIndex, RetrievedChunk chunk) {
        String path = (chunk.filePath() == null || chunk.filePath().isBlank())
                ? "unknown"
                : chunk.filePath();
        String similarity = String.format(Locale.ROOT, "%.3f", chunk.similarity());

        return "[SOURCE " + sourceIndex + ": " + path
                + ":" + chunk.startLine() + "-" + chunk.endLine()
                + " (similarity=" + similarity + ")]\n"
                + chunk.content();
    }

    /**
     * Result containing the exact formatted prompt context and matching source citations.
     */
    public record BuiltRagContext(String context, List<RagSourceReference> sources) {
        public boolean isEmpty() {
            return context == null || context.isBlank() || sources == null || sources.isEmpty();
        }
    }
}
