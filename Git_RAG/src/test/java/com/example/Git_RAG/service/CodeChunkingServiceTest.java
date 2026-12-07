package com.example.Git_RAG.service;

import com.example.Git_RAG.config.ChunkingProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.entity.IndexedFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeChunkingServiceTest {

    private ChunkingProperties properties;
    private CodeChunkingService codeChunkingService;

    @BeforeEach
    void setUp() {
        properties = new ChunkingProperties();
        FallbackLineChunker fallback = new FallbackLineChunker(properties);
        JavaTreeSitterChunker javaChunker = new JavaTreeSitterChunker(properties, fallback);
        codeChunkingService = new CodeChunkingService(javaChunker, fallback);
    }

    @Test
    void routesJavaIndexedFileToTreeSitterChunker() {
        IndexedFile file = IndexedFile.builder()
                .filePath("src/main/java/com/example/Hello.java")
                .fileName("Hello.java")
                .fileExtension("java")
                .fileSize(120L)
                .githubBlobSha("sha-hello")
                .language("Java")
                .content("""
                        package com.example;

                        public class Hello {
                            public String greet() {
                                return "hi";
                            }
                        }
                        """)
                .build();

        List<CodeChunkCandidate> chunks = codeChunkingService.chunkFile(file);

        assertEquals(2, chunks.size());
        assertEquals("CLASS_HEADER", chunks.get(0).chunkType());
        assertEquals("METHOD", chunks.get(1).chunkType());
        assertEquals("Hello.greet", chunks.get(1).symbolName());
        assertEquals("sha-hello", chunks.get(1).githubBlobSha());
    }

    @Test
    void routesUnsupportedLanguagesToOverlappingFallbackLineChunker() {
        properties.setFallbackMaxLines(4);
        properties.setFallbackOverlapLines(1);

        String pythonSource = """
                def step_one():
                    return 1

                def step_two():
                    return 2

                def step_three():
                    return 3
                """;

        List<CodeChunkCandidate> chunks = codeChunkingService.chunkSource(
                "scripts/pipeline.py",
                "Python",
                "sha-py",
                pythonSource
        );

        assertTrue(chunks.size() >= 2);
        assertTrue(chunks.stream().allMatch(c -> "FALLBACK_BLOCK".equals(c.chunkType())));
        assertEquals("pipeline.py", chunks.get(0).symbolName());
        assertEquals("Python", chunks.get(0).language());
        assertEquals(1, chunks.get(0).startLine());
        assertEquals(4, chunks.get(0).endLine());
        // With overlap=1, chunk 1 starts at line 4
        assertEquals(4, chunks.get(1).startLine());
        assertEquals(0, chunks.get(0).chunkIndex());
        assertEquals(1, chunks.get(1).chunkIndex());
    }
}
