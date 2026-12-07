package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.exception.EmbeddingException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OllamaEmbeddingClientTest {

    private HttpServer server;
    private OllamaProperties properties;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        properties = new OllamaProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        properties.setEmbeddingModel("nomic-embed-text");
        properties.setExpectedDimensions(768);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void embedBatchPostsWithTruncateFalseAndValidates768Dimensions() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        String vector768 = buildJsonVector(768, 0.25);

        server.createContext("/api/embed", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String responseJson = """
                    {
                      "model": "nomic-embed-text",
                      "embeddings": [%s, %s]
                    }
                    """.formatted(vector768, vector768);
            sendJson(exchange, 200, responseJson);
        });
        server.start();

        OllamaEmbeddingClient client = new OllamaEmbeddingClient(properties);
        List<float[]> vectors = client.embedBatch(List.of("search_document: a", "search_document: b"));

        assertTrue(capturedBody.get().contains("\"truncate\":false"));
        assertTrue(capturedBody.get().contains("\"model\":\"nomic-embed-text\""));
        assertEquals(2, vectors.size());
        assertEquals(768, vectors.get(0).length);
        assertEquals(0.25f, vectors.get(0)[0]);
    }

    @Test
    void rejectsWrongDimensionsAndFlagsContextLengthErrors() {
        String wrongVector = buildJsonVector(512, 0.1);

        server.createContext("/api/embed", exchange -> {
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (req.contains("too_long")) {
                sendJson(exchange, 400, "{\"error\":\"input length exceeds the context length\"}");
                return;
            }
            sendJson(exchange, 200, "{\"model\":\"nomic-embed-text\",\"embeddings\":[" + wrongVector + "]}");
        });
        server.start();

        OllamaEmbeddingClient client = new OllamaEmbeddingClient(properties);

        EmbeddingException dimEx = assertThrows(
                EmbeddingException.class,
                () -> client.embedBatch(List.of("search_document: ok"))
        );
        assertFalse(dimEx.isContextLengthExceeded());
        assertTrue(dimEx.getMessage().contains("expected 768"));

        EmbeddingException ctxEx = assertThrows(
                EmbeddingException.class,
                () -> client.embedBatch(List.of("search_document: too_long"))
        );
        assertTrue(ctxEx.isContextLengthExceeded());
    }

    @Test
    void checksModelPresenceViaTagsEndpoint() {
        server.createContext("/api/tags", exchange ->
                sendJson(exchange, 200, """
                        {
                          "models": [
                            { "name": "nomic-embed-text:latest", "model": "nomic-embed-text:latest" }
                          ]
                        }
                        """));
        server.start();

        OllamaEmbeddingClient client = new OllamaEmbeddingClient(properties);
        client.ensureModelAvailable();

        properties.setEmbeddingModel("missing-model");
        assertThrows(EmbeddingException.class, client::ensureModelAvailable);
    }

    private String buildJsonVector(int dims, double value) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < dims; i++) {
            if (i > 0) sb.append(',');
            sb.append(value);
        }
        sb.append(']');
        return sb.toString();
    }

    private void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
