package com.example.Git_RAG.service;

import com.example.Git_RAG.config.ChunkingProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.treesitter.TSParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaTreeSitterChunkerTest {

    private ChunkingProperties properties;
    private JavaTreeSitterChunker chunker;

    @BeforeEach
    void setUp() {
        properties = new ChunkingProperties();
        FallbackLineChunker fallback = new FallbackLineChunker(properties);
        chunker = new JavaTreeSitterChunker(properties, fallback);
    }

    @Test
    void extractsClassConstructorMethodsAndPackageImportContext() {
        String source = """
                package com.example.billing;

                import java.math.BigDecimal;
                import java.util.Objects;

                /**
                 * Calculates invoice totals.
                 */
                public class InvoiceCalculator {
                    private final BigDecimal taxRate;

                    public InvoiceCalculator(BigDecimal taxRate) {
                        this.taxRate = Objects.requireNonNull(taxRate);
                    }

                    public BigDecimal computeTotal(BigDecimal subtotal) {
                        return subtotal.add(subtotal.multiply(taxRate));
                    }

                    public boolean isZero(BigDecimal amount) {
                        return amount.compareTo(BigDecimal.ZERO) == 0;
                    }
                }
                """;

        List<CodeChunkCandidate> chunks = chunker.chunk(
                "src/main/java/com/example/billing/InvoiceCalculator.java",
                "blob-invoice-1",
                source
        );

        assertEquals(4, chunks.size());

        CodeChunkCandidate header = chunks.get(0);
        assertEquals("CLASS_HEADER", header.chunkType());
        assertEquals("InvoiceCalculator", header.symbolName());
        assertEquals(0, header.chunkIndex());
        assertTrue(header.content().contains("package com.example.billing;"));
        assertTrue(header.content().contains("import java.math.BigDecimal;"));
        assertTrue(header.content().contains("private final BigDecimal taxRate;"));
        assertFalse(header.content().contains("computeTotal"));

        CodeChunkCandidate ctor = chunks.get(1);
        assertEquals("CONSTRUCTOR", ctor.chunkType());
        assertEquals("InvoiceCalculator.InvoiceCalculator", ctor.symbolName());
        assertEquals(1, ctor.chunkIndex());
        assertTrue(ctor.content().contains("package com.example.billing;"));
        assertTrue(ctor.content().contains("this.taxRate = Objects.requireNonNull(taxRate);"));

        CodeChunkCandidate compute = chunks.get(2);
        assertEquals("METHOD", compute.chunkType());
        assertEquals("InvoiceCalculator.computeTotal", compute.symbolName());
        assertEquals(2, compute.chunkIndex());
        assertTrue(compute.content().contains("subtotal.multiply(taxRate)"));
        assertFalse(compute.content().contains("isZero"));

        CodeChunkCandidate isZero = chunks.get(3);
        assertEquals("METHOD", isZero.chunkType());
        assertEquals("InvoiceCalculator.isZero", isZero.symbolName());
        assertEquals(3, isZero.chunkIndex());
    }

    @Test
    void extractsInterfacesEnumsRecordsAndNestedClasses() {
        String source = """
                package com.example.model;

                public interface StorageEngine {
                    String readKey(String key);
                }

                public enum Status {
                    OPEN,
                    CLOSED;

                    public boolean isTerminal() {
                        return this == CLOSED;
                    }
                }

                public record Point(int x, int y) {
                    public Point {
                        if (x < 0 || y < 0) {
                            throw new IllegalArgumentException("Negative");
                        }
                    }

                    public int manhattan() {
                        return x + y;
                    }
                }

                public class Outer {
                    public static class Inner {
                        public String ping() {
                            return "pong";
                        }
                    }
                }
                """;

        List<CodeChunkCandidate> chunks = chunker.chunk("Models.java", "blob-models", source);

        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("INTERFACE_HEADER") && c.symbolName().equals("StorageEngine")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("METHOD") && c.symbolName().equals("StorageEngine.readKey")));

        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("ENUM_HEADER") && c.symbolName().equals("Status")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("METHOD") && c.symbolName().equals("Status.isTerminal")));

        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("RECORD_HEADER") && c.symbolName().equals("Point")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("CONSTRUCTOR") && c.symbolName().equals("Point.Point")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("METHOD") && c.symbolName().equals("Point.manhattan")));

        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("CLASS_HEADER") && c.symbolName().equals("Outer")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("CLASS_HEADER") && c.symbolName().equals("Outer.Inner")));
        assertTrue(chunks.stream().anyMatch(c ->
                c.chunkType().equals("METHOD") && c.symbolName().equals("Outer.Inner.ping")));
    }

    @Test
    void handlesMultiByteUtf8CharactersWithoutOffsetCorruption() {
        String source = """
                package com.example.i18n;

                // Café résumé → 🚀 multi-byte UTF-8 comment • 日本語
                public class Greeter {
                    private final String badge = "🚀→é";

                    // Say hello with rocket 🚀 and arrow →
                    public String hello(String name) {
                        return "🚀 Hello, " + name + " → Café";
                    }

                    public String bye() {
                        return "Bye • é";
                    }
                }
                """;

        List<CodeChunkCandidate> chunks = chunker.chunk("Greeter.java", "blob-utf8", source);

        CodeChunkCandidate helloChunk = chunks.stream()
                .filter(c -> "Greeter.hello".equals(c.symbolName()))
                .findFirst()
                .orElseThrow();

        assertTrue(helloChunk.content().contains("public String hello(String name)"));
        assertTrue(helloChunk.content().contains("return \"🚀 Hello, \" + name + \" → Café\";"));
        assertTrue(helloChunk.content().trim().endsWith("}"));
        assertFalse(helloChunk.content().contains("bye()"));

        CodeChunkCandidate byeChunk = chunks.stream()
                .filter(c -> "Greeter.bye".equals(c.symbolName()))
                .findFirst()
                .orElseThrow();

        assertTrue(byeChunk.content().startsWith("package com.example.i18n;"));
        assertTrue(byeChunk.content().contains("public String bye()"));
        assertTrue(byeChunk.content().contains("return \"Bye • é\";"));
    }

    @Test
    void splitsLargeMethodIntoOrderedLineChunks() {
        properties.setMaxChunkChars(280);
        properties.setFallbackOverlapLines(2);

        StringBuilder methodBody = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            methodBody.append("        sum += ").append(i).append("; // step ").append(i).append("\n");
        }

        String source = """
                package com.example.math;

                public class BigProcessor {
                    public int process() {
                        int sum = 0;
                """ + methodBody + """
                        return sum;
                    }
                }
                """;

        List<CodeChunkCandidate> chunks = chunker.chunk("BigProcessor.java", "blob-big", source);

        List<CodeChunkCandidate> methodSplits = chunks.stream()
                .filter(c -> "BigProcessor.process".equals(c.symbolName()))
                .toList();

        assertTrue(methodSplits.size() > 1, "Expected oversized method to be split across chunks");
        for (int i = 0; i < methodSplits.size(); i++) {
            CodeChunkCandidate split = methodSplits.get(i);
            assertEquals("METHOD", split.chunkType());
            assertTrue(split.content().length() <= properties.getMaxChunkChars(),
                    "Split chunk exceeded maxChunkChars: " + split.content().length());
            assertTrue(split.startLine() <= split.endLine());
            if (i > 0) {
                assertTrue(split.startLine() >= methodSplits.get(i - 1).startLine());
            }
        }
        assertEquals("return sum;", methodSplits.getLast().content().lines()
                .map(String::trim)
                .filter(l -> l.equals("return sum;"))
                .findFirst()
                .orElse(""));
    }

    @Test
    void fallsBackToLineChunksWhenJavaHasSyntaxErrors() {
        String brokenSource = """
                package com.example.broken;

                public class Broken {
                    public void oops( {
                        int x = ;
                """;

        List<CodeChunkCandidate> chunks = chunker.chunk("Broken.java", "blob-broken", brokenSource);

        assertFalse(chunks.isEmpty());
        assertTrue(chunks.stream().allMatch(c -> "FALLBACK_BLOCK".equals(c.chunkType())));
        assertEquals("Broken.java", chunks.getFirst().symbolName());
        assertEquals(1, chunks.getFirst().startLine());
    }

    @Test
    void doesNotShareUnsafeTSParserAcrossConcurrentTasks() throws Exception {
        Set<TSParser> seenParsers = Collections.newSetFromMap(new IdentityHashMap<>());
        JavaTreeSitterChunker trackingChunker = new JavaTreeSitterChunker(properties, new FallbackLineChunker(properties)) {
            @Override
            protected TSParser createParser() {
                TSParser parser = super.createParser();
                synchronized (seenParsers) {
                    seenParsers.add(parser);
                }
                return parser;
            }
        };

        int taskCount = 12;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<List<CodeChunkCandidate>>> tasks = new ArrayList<>();
            for (int i = 0; i < taskCount; i++) {
                final int idx = i;
                tasks.add(() -> trackingChunker.chunk(
                        "Worker" + idx + ".java",
                        "sha-" + idx,
                        "package p" + idx + "; public class Worker" + idx
                                + " { public int work() { return " + idx + "; } }"
                ));
            }

            List<Future<List<CodeChunkCandidate>>> futures = pool.invokeAll(tasks);
            for (int i = 0; i < taskCount; i++) {
                List<CodeChunkCandidate> result = futures.get(i).get();
                assertEquals(2, result.size());
                assertEquals("Worker" + i + ".work", result.get(1).symbolName());
                assertTrue(result.get(1).content().contains("return " + i + ";"));
            }

            assertEquals(taskCount, seenParsers.size());
            assertNotSame(trackingChunker.createParser(), trackingChunker.createParser());
        } finally {
            pool.shutdownNow();
        }
    }
}
