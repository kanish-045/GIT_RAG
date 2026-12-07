package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.exception.EmbeddingException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Formats source-code chunks with nomic-embed-text document prefixes, enforces context limits
 * without silent truncation, and orchestrates batched local embedding generation.
 */
@Service
public class EmbeddingService {

    private static final String DOCUMENT_PREFIX = "search_document: ";
    private static final String QUERY_PREFIX = "search_query: ";

    private final OllamaEmbeddingClient ollamaClient;
    private final OllamaProperties properties;

    public EmbeddingService(OllamaEmbeddingClient ollamaClient, OllamaProperties properties) {
        this.ollamaClient = ollamaClient;
        this.properties = properties;
    }

    /**
     * Generates a query embedding using nomic-embed-text's search_query prefix without silent truncation.
     */
    public float[] embedQuery(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Question must not be blank.");
        }

        String formattedQuery = formatQueryInput(question);
        if (estimateCodeTokens(formattedQuery) > effectiveTokenBudget()) {
            throw new IllegalArgumentException(
                    "Question exceeds the maximum embedding token budget (" + effectiveTokenBudget() + " tokens)."
            );
        }

        List<float[]> vectors;
        try {
            vectors = ollamaClient.embedBatch(List.of(formattedQuery));
        } catch (EmbeddingException ex) {
            if (ex.isContextLengthExceeded()) {
                throw new IllegalArgumentException(
                        "Question exceeds the local embedding model context length.",
                        ex
                );
            }
            throw ex;
        }

        if (vectors == null || vectors.size() != 1) {
            throw new EmbeddingException("Ollama /api/embed did not return a single query vector.");
        }

        float[] vector = vectors.get(0);
        int expectedDimensions = properties.getExpectedDimensions();
        if (vector == null || vector.length != expectedDimensions) {
            int actual = vector != null ? vector.length : 0;
            throw new EmbeddingException(
                    "Invalid query embedding dimension: expected " + expectedDimensions + ", got " + actual
            );
        }
        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new EmbeddingException("Non-finite query embedding value at dimension " + i);
            }
        }
        return vector;
    }

    /**
     * Formats a user question with nomic-embed-text's search_query prefix.
     */
    public String formatQueryInput(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Question must not be blank.");
        }
        return QUERY_PREFIX + question.trim();
    }

    /**
     * Ensures no chunk exceeds the model context limit, embeds them in batches using Ollama,
     * and returns embedded chunks with contiguous 0-based chunk indices.
     */
    public List<EmbeddedCodeChunk> embedChunks(List<CodeChunkCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }

        List<CodeChunkCandidate> safeChunks = prepareSafeChunks(candidates);
        if (safeChunks.isEmpty()) {
            return List.of();
        }

        int batchSize = Math.max(1, properties.getBatchSize());
        List<EmbeddedCodeChunk> embedded = new ArrayList<>(safeChunks.size());

        for (int start = 0; start < safeChunks.size(); start += batchSize) {
            int end = Math.min(safeChunks.size(), start + batchSize);
            List<CodeChunkCandidate> batch = safeChunks.subList(start, end);
            embedded.addAll(embedBatchWithContextRecovery(batch, 0));
        }

        return reindexEmbeddedChunks(embedded);
    }

    /**
     * Splits any candidate whose formatted document input exceeds the safe token budget so that
     * all original source code is preserved without relying on Ollama truncation.
     */
    public List<CodeChunkCandidate> prepareSafeChunks(List<CodeChunkCandidate> candidates) {
        int maxTokens = effectiveTokenBudget();
        List<CodeChunkCandidate> prepared = new ArrayList<>();

        for (CodeChunkCandidate candidate : candidates) {
            if (candidate == null || candidate.content() == null || candidate.content().isBlank()) {
                continue;
            }
            String formatted = formatDocumentInput(candidate);
            if (estimateCodeTokens(formatted) <= maxTokens) {
                prepared.add(candidate);
            } else {
                prepared.addAll(splitCandidateToBudget(candidate, maxTokens));
            }
        }
        return reindexCandidates(prepared);
    }

    /**
     * Formats a chunk using the nomic-embed-text document prefix while keeping persisted chunk content unmodified.
     */
    public String formatDocumentInput(CodeChunkCandidate candidate) {
        String header = DOCUMENT_PREFIX
                + "File: " + safeText(candidate.filePath())
                + "\nSymbol: " + safeText(candidate.symbolName())
                + "\n\n";
        return header + candidate.content();
    }

    /**
     * Conservative token estimator for source code (handles punctuation/symbol-heavy code safely).
     */
    int estimateCodeTokens(String text) {
        return estimateTokenCount(text);
    }

    /**
     * Shared conservative token estimator usable without an {@link EmbeddingService} instance.
     */
    static int estimateTokenCount(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int lexicalTokens = 0;
        int alphaNumRun = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') {
                alphaNumRun++;
            } else {
                if (alphaNumRun > 0) {
                    lexicalTokens += Math.max(1, (alphaNumRun + 3) / 4);
                    alphaNumRun = 0;
                }
                if (!Character.isWhitespace(c)) {
                    lexicalTokens++;
                }
            }
        }
        if (alphaNumRun > 0) {
            lexicalTokens += Math.max(1, (alphaNumRun + 3) / 4);
        }

        int charFloorEstimate = (int) Math.ceil(text.length() / 2.2);
        return Math.max(lexicalTokens, charFloorEstimate);
    }

    private List<EmbeddedCodeChunk> embedBatchWithContextRecovery(List<CodeChunkCandidate> batch, int splitDepth) {
        List<String> formattedInputs = batch.stream()
                .map(this::formatDocumentInput)
                .toList();
        try {
            List<float[]> vectors = ollamaClient.embedBatch(formattedInputs);
            List<EmbeddedCodeChunk> result = new ArrayList<>(batch.size());
            for (int i = 0; i < batch.size(); i++) {
                result.add(new EmbeddedCodeChunk(batch.get(i), vectors.get(i)));
            }
            return result;
        } catch (EmbeddingException ex) {
            if (!ex.isContextLengthExceeded()) {
                throw ex;
            }
            if (batch.size() > 1) {
                int mid = batch.size() / 2;
                List<EmbeddedCodeChunk> combined = new ArrayList<>(batch.size());
                combined.addAll(embedBatchWithContextRecovery(batch.subList(0, mid), splitDepth));
                combined.addAll(embedBatchWithContextRecovery(batch.subList(mid, batch.size()), splitDepth));
                return combined;
            }

            if (splitDepth >= properties.getMaxContextSplitDepth()) {
                throw new EmbeddingException(
                        "Code chunk in " + batch.getFirst().filePath()
                                + " still exceeds Ollama context limit after " + splitDepth + " splits.",
                        true,
                        ex
                );
            }

            List<CodeChunkCandidate> halves = splitCandidateInHalf(batch.getFirst());
            if (halves.size() < 2) {
                throw ex;
            }
            List<EmbeddedCodeChunk> combined = new ArrayList<>(2);
            for (CodeChunkCandidate half : halves) {
                combined.addAll(embedBatchWithContextRecovery(List.of(half), splitDepth + 1));
            }
            return combined;
        }
    }

    private List<CodeChunkCandidate> splitCandidateToBudget(CodeChunkCandidate candidate, int maxTokens) {
        String headerOnly = DOCUMENT_PREFIX
                + "File: " + safeText(candidate.filePath())
                + "\nSymbol: " + safeText(candidate.symbolName())
                + "\n\n";
        int headerTokens = estimateCodeTokens(headerOnly);
        int bodyTokenBudget = Math.max(64, maxTokens - headerTokens);

        String normalized = candidate.content().replace("\r\n", "\n").replace("\r", "\n");
        List<String> lines = Arrays.asList(normalized.split("\n", -1));

        List<CodeChunkCandidate> parts = new ArrayList<>();
        StringBuilder currentContent = new StringBuilder();
        int currentStartLine = candidate.startLine();
        int currentLineCursor = candidate.startLine();

        for (String line : lines) {
            if (estimateCodeTokens(line) > bodyTokenBudget) {
                if (currentContent.length() > 0) {
                    parts.add(copyWithRange(
                            candidate,
                            currentStartLine,
                            currentLineCursor - 1,
                            currentContent.toString()
                    ));
                    currentContent.setLength(0);
                }
                for (String segment : splitSingleLongLine(line, bodyTokenBudget)) {
                    parts.add(copyWithRange(
                            candidate,
                            currentLineCursor,
                            currentLineCursor,
                            segment
                    ));
                }
                currentLineCursor++;
                currentStartLine = currentLineCursor;
                continue;
            }

            String candidateText = currentContent.length() == 0
                    ? line
                    : currentContent + "\n" + line;

            if (currentContent.length() > 0 && estimateCodeTokens(candidateText) > bodyTokenBudget) {
                parts.add(copyWithRange(
                        candidate,
                        currentStartLine,
                        currentLineCursor - 1,
                        currentContent.toString()
                ));
                currentContent.setLength(0);
                currentContent.append(line);
                currentStartLine = currentLineCursor;
            } else {
                if (currentContent.length() > 0) {
                    currentContent.append('\n');
                }
                currentContent.append(line);
            }
            currentLineCursor++;
        }

        if (currentContent.length() > 0) {
            int endLine = Math.max(currentStartLine, Math.min(candidate.endLine(), currentLineCursor - 1));
            parts.add(copyWithRange(candidate, currentStartLine, endLine, currentContent.toString()));
        }

        return parts;
    }

    private List<CodeChunkCandidate> splitCandidateInHalf(CodeChunkCandidate candidate) {
        String normalized = candidate.content().replace("\r\n", "\n").replace("\r", "\n");
        List<String> lines = Arrays.asList(normalized.split("\n", -1));

        if (lines.size() > 1) {
            int mid = lines.size() / 2;
            String firstHalf = String.join("\n", lines.subList(0, mid));
            String secondHalf = String.join("\n", lines.subList(mid, lines.size()));
            int firstEndLine = candidate.startLine() + mid - 1;
            int secondStartLine = firstEndLine + 1;
            int secondEndLine = Math.max(secondStartLine, candidate.endLine());

            List<CodeChunkCandidate> halves = new ArrayList<>(2);
            if (!firstHalf.isBlank()) {
                halves.add(copyWithRange(candidate, candidate.startLine(), firstEndLine, firstHalf));
            }
            if (!secondHalf.isBlank()) {
                halves.add(copyWithRange(candidate, secondStartLine, secondEndLine, secondHalf));
            }
            return halves;
        }

        if (normalized.length() < 2) {
            return List.of(candidate);
        }

        int midChar = normalized.length() / 2;
        if (midChar > 0 && Character.isHighSurrogate(normalized.charAt(midChar - 1))) {
            midChar++;
        }
        String firstHalf = normalized.substring(0, midChar);
        String secondHalf = normalized.substring(midChar);
        List<CodeChunkCandidate> halves = new ArrayList<>(2);
        if (!firstHalf.isBlank()) {
            halves.add(copyWithRange(candidate, candidate.startLine(), candidate.endLine(), firstHalf));
        }
        if (!secondHalf.isBlank()) {
            halves.add(copyWithRange(candidate, candidate.startLine(), candidate.endLine(), secondHalf));
        }
        return halves;
    }

    private List<String> splitSingleLongLine(String line, int tokenBudget) {
        int safeCharMax = Math.max(64, (int) (tokenBudget * 1.5));
        List<String> segments = new ArrayList<>();
        int start = 0;
        while (start < line.length()) {
            int end = Math.min(line.length(), start + safeCharMax);
            if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) {
                end--;
            }
            String candidate = line.substring(start, end);
            while (candidate.length() > 16 && estimateCodeTokens(candidate) > tokenBudget) {
                end = start + Math.max(16, (end - start) / 2);
                if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) {
                    end--;
                }
                candidate = line.substring(start, end);
            }
            if (!candidate.isBlank()) {
                segments.add(candidate);
            }
            start = end;
        }
        return segments;
    }

    private int effectiveTokenBudget() {
        return Math.max(128, properties.getModelContextTokens() - properties.getSafetyMarginTokens());
    }

    private CodeChunkCandidate copyWithRange(
            CodeChunkCandidate original,
            int startLine,
            int endLine,
            String content
    ) {
        int safeStart = Math.max(1, startLine);
        int safeEnd = Math.max(safeStart, endLine);
        return new CodeChunkCandidate(
                original.filePath(),
                original.chunkType(),
                original.symbolName(),
                safeStart,
                safeEnd,
                content,
                0,
                original.language(),
                original.githubBlobSha()
        );
    }

    private List<CodeChunkCandidate> reindexCandidates(List<CodeChunkCandidate> items) {
        List<CodeChunkCandidate> result = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            CodeChunkCandidate c = items.get(i);
            result.add(new CodeChunkCandidate(
                    c.filePath(),
                    c.chunkType(),
                    c.symbolName(),
                    c.startLine(),
                    c.endLine(),
                    c.content(),
                    i,
                    c.language(),
                    c.githubBlobSha()
            ));
        }
        return result;
    }

    private List<EmbeddedCodeChunk> reindexEmbeddedChunks(List<EmbeddedCodeChunk> items) {
        List<EmbeddedCodeChunk> result = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++) {
            EmbeddedCodeChunk item = items.get(i);
            CodeChunkCandidate c = item.chunk();
            CodeChunkCandidate reindexed = new CodeChunkCandidate(
                    c.filePath(),
                    c.chunkType(),
                    c.symbolName(),
                    c.startLine(),
                    c.endLine(),
                    c.content(),
                    i,
                    c.language(),
                    c.githubBlobSha()
            );
            result.add(new EmbeddedCodeChunk(reindexed, item.embedding()));
        }
        return result;
    }

    private String safeText(String value) {
        return value != null ? value : "";
    }
}
