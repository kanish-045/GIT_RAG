package com.example.Git_RAG.service;

import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.RagSourceReference;
import com.example.Git_RAG.dto.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagContextBuilderTest {

    @Test
    void buildsDeterministicContextAndMatchingSourcesWithinCharBudgetWithoutTruncation() {
        RagProperties properties = new RagProperties();
        // Big enough for chunk 1 and chunk 3, but chunk 2 is too big
        String body1 = "public void first() {}";
        String body2 = "x".repeat(200);
        String body3 = "public void third() {}";

        RetrievedChunk chunk1 = chunk(1L, 10L, "src/A.java", 0, 1, 3, body1, 0.91);
        RetrievedChunk chunk2 = chunk(2L, 11L, "src/Big.java", 0, 10, 40, body2, 0.85);
        RetrievedChunk chunk3 = chunk(3L, 12L, "src/C.java", 1, 5, 8, body3, 0.78);

        RagProperties measuringProps = new RagProperties();
        measuringProps.setMaxContextChars(10000);
        RagContextBuilder fullBuilder = new RagContextBuilder(measuringProps);
        RagContextBuilder.BuiltRagContext expectedTwo = fullBuilder.buildContext(List.of(chunk1, chunk3));
        int exactTwoLength = expectedTwo.context().length();

        properties.setMaxContextChars(exactTwoLength);
        RagContextBuilder boundedBuilder = new RagContextBuilder(properties);

        RagContextBuilder.BuiltRagContext result = boundedBuilder.buildContext(List.of(chunk1, chunk2, chunk3));

        assertFalse(result.isEmpty());
        assertTrue(result.context().length() <= properties.getMaxContextChars());
        assertTrue(result.context().contains(body1));
        assertFalse(result.context().contains(body2));
        assertTrue(result.context().contains(body3));
        assertTrue(result.context().contains("[SOURCE 1: src/A.java:1-3 (similarity=0.910)]"));
        assertTrue(result.context().contains("[SOURCE 2: src/C.java:5-8 (similarity=0.780)]"));

        List<RagSourceReference> sources = result.sources();
        assertEquals(2, sources.size());
        assertEquals(1, sources.get(0).sourceIndex());
        assertEquals(1L, sources.get(0).chunkId());
        assertEquals(2, sources.get(1).sourceIndex());
        assertEquals(3L, sources.get(1).chunkId());
    }

    @Test
    void returnsEmptyContextWhenNoChunkFitsWithinBudget() {
        RagProperties properties = new RagProperties();
        properties.setMaxContextChars(40);
        RagContextBuilder builder = new RagContextBuilder(properties);

        RetrievedChunk tooLarge = chunk(1L, 10L, "src/App.java", 0, 1, 10, "public class App { void run() {} }", 0.9);
        RagContextBuilder.BuiltRagContext result = builder.buildContext(List.of(tooLarge));

        assertTrue(result.isEmpty());
        assertEquals("", result.context());
        assertTrue(result.sources().isEmpty());
    }

    private RetrievedChunk chunk(
            Long id,
            Long fileId,
            String path,
            int chunkIndex,
            int startLine,
            int endLine,
            String content,
            double similarity
    ) {
        return new RetrievedChunk(
                id, fileId, path, "Java", chunkIndex, startLine, endLine, content, 1.0 - similarity, similarity
        );
    }
}
