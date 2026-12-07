package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.exception.EmbeddingException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmbeddingServiceTest {

    @Mock
    private OllamaEmbeddingClient ollamaClient;

    @Captor
    private ArgumentCaptor<List<String>> batchCaptor;

    private OllamaProperties properties;
    private EmbeddingService embeddingService;

    @BeforeEach
    void setUp() {
        properties = new OllamaProperties();
        properties.setBatchSize(2);
        properties.setExpectedDimensions(768);
        properties.setModelContextTokens(2048);
        properties.setSafetyMarginTokens(256);
        embeddingService = new EmbeddingService(ollamaClient, properties);
    }

    @Test
    void formatsWithSearchDocumentPrefixAndBatchesRequests() {
        List<CodeChunkCandidate> inputs = List.of(
                chunk("src/A.java", "A.m1", 1, 3, "void m1() {}", 0),
                chunk("src/A.java", "A.m2", 4, 6, "void m2() {}", 1),
                chunk("src/A.java", "A.m3", 7, 9, "void m3() {}", 2)
        );

        when(ollamaClient.embedBatch(anyList())).thenAnswer(invocation -> {
            List<String> batch = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                vectors.add(constantVector(0.5f));
            }
            return vectors;
        });

        List<EmbeddedCodeChunk> embedded = embeddingService.embedChunks(inputs);

        assertEquals(3, embedded.size());
        verify(ollamaClient, times(2)).embedBatch(anyList());

        verify(ollamaClient, times(2)).embedBatch(batchCaptor.capture());
        List<String> firstBatch = batchCaptor.getAllValues().get(0);
        assertEquals(2, firstBatch.size());
        assertTrue(firstBatch.get(0).startsWith("search_document: File: src/A.java\nSymbol: A.m1\n\n"));
        assertEquals("void m1() {}", embedded.get(0).chunk().content());
    }

    @Test
    void splitsOversizedChunkProactivelyWithoutLosingCode() {
        properties.setModelContextTokens(180);
        properties.setSafetyMarginTokens(30); // budget = 150 tokens

        StringBuilder bigBody = new StringBuilder();
        for (int i = 1; i <= 20; i++) {
            bigBody.append("int lineValue").append(i).append(" = ").append(i).append(" + 42;\n");
        }
        String original = bigBody.toString().stripTrailing();

        CodeChunkCandidate oversized = chunk("src/Big.java", "Big.run", 10, 29, original, 0);

        when(ollamaClient.embedBatch(anyList())).thenAnswer(invocation -> {
            List<String> batch = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                vectors.add(constantVector(0.1f));
            }
            return vectors;
        });

        List<EmbeddedCodeChunk> result = embeddingService.embedChunks(List.of(oversized));

        assertTrue(result.size() > 1);
        String reconstructed = result.stream()
                .map(item -> item.chunk().content())
                .collect(Collectors.joining("\n"));
        assertEquals(original, reconstructed);
        for (int i = 0; i < result.size(); i++) {
            assertEquals(i, result.get(i).chunk().chunkIndex());
            assertTrue(result.get(i).chunk().startLine() >= 10);
            assertTrue(result.get(i).chunk().endLine() <= 29);
        }
    }

    @Test
    void bisectsAndRetriesWhenOllamaRejectsChunkForContextLength() {
        String fourLines = "line1();\nline2();\nline3();\nline4();";
        CodeChunkCandidate candidate = chunk("src/Dense.java", "Dense.fn", 1, 4, fourLines, 0);

        when(ollamaClient.embedBatch(anyList())).thenAnswer(invocation -> {
            List<String> batch = invocation.getArgument(0);
            String payload = batch.getFirst();
            if (payload.contains("line1()") && payload.contains("line4()")) {
                throw new EmbeddingException("input length exceeds the context length", true, null);
            }
            return List.of(constantVector(0.7f));
        });

        List<EmbeddedCodeChunk> result = embeddingService.embedChunks(List.of(candidate));

        assertEquals(2, result.size());
        assertEquals("line1();\nline2();", result.get(0).chunk().content());
        assertEquals(1, result.get(0).chunk().startLine());
        assertEquals(2, result.get(0).chunk().endLine());
        assertEquals(0, result.get(0).chunk().chunkIndex());

        assertEquals("line3();\nline4();", result.get(1).chunk().content());
        assertEquals(3, result.get(1).chunk().startLine());
        assertEquals(4, result.get(1).chunk().endLine());
        assertEquals(1, result.get(1).chunk().chunkIndex());
    }

    @Test
    void embedQueryPrependsSearchQueryPrefixAndReturnsValidatedVector() {
        float[] expectedVector = constantVector(0.35f);
        when(ollamaClient.embedBatch(anyList())).thenReturn(List.of(expectedVector));

        float[] actual = embeddingService.embedQuery("  How does indexing work?  ");

        verify(ollamaClient).embedBatch(batchCaptor.capture());
        assertEquals(List.of("search_query: How does indexing work?"), batchCaptor.getValue());
        assertArrayEquals(expectedVector, actual);
    }

    @Test
    void embedQueryRejectsBlankOrOversizedQuestionWithoutSilentTruncation() {
        assertThrows(IllegalArgumentException.class, () -> embeddingService.embedQuery("   "));
        verify(ollamaClient, never()).embedBatch(anyList());

        properties.setModelContextTokens(150);
        properties.setSafetyMarginTokens(22); // effective budget = 128
        String longQuestion = "word ".repeat(200);
        assertThrows(IllegalArgumentException.class, () -> embeddingService.embedQuery(longQuestion));
        verify(ollamaClient, never()).embedBatch(anyList());

        properties.setModelContextTokens(2048);
        properties.setSafetyMarginTokens(256);
        when(ollamaClient.embedBatch(anyList()))
                .thenThrow(new EmbeddingException("context length exceeded", true, null));
        assertThrows(IllegalArgumentException.class, () -> embeddingService.embedQuery("Valid short text"));
    }

    @Test
    void embedQueryRejectsWrongVectorDimension() {
        when(ollamaClient.embedBatch(anyList())).thenReturn(List.of(new float[10]));
        assertThrows(EmbeddingException.class, () -> embeddingService.embedQuery("Where is auth?"));
    }

    private CodeChunkCandidate chunk(
            String filePath,
            String symbolName,
            int startLine,
            int endLine,
            String content,
            int chunkIndex
    ) {
        return new CodeChunkCandidate(
                filePath,
                "METHOD",
                symbolName,
                startLine,
                endLine,
                content,
                chunkIndex,
                "Java",
                "sha-1"
        );
    }

    private float[] constantVector(float value) {
        float[] v = new float[768];
        for (int i = 0; i < v.length; i++) {
            v[i] = value;
        }
        return v;
    }
}
