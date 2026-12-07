package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.ChatMessage;
import com.example.Git_RAG.exception.OllamaGenerationException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class OllamaChatClientTest {

    private HttpServer server;
    private OllamaProperties ollamaProperties;
    private RagProperties ragProperties;
    private OllamaConcurrencyGate concurrencyGate;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        ollamaProperties = new OllamaProperties();
        ollamaProperties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        ollamaProperties.setConnectTimeoutMs(2000);
        ollamaProperties.setMaxConcurrentRequests(1);

        ragProperties = new RagProperties();
        ragProperties.setChatModel("qwen2.5-coder:1.5b");
        ragProperties.setChatNumCtx(4096);
        ragProperties.setChatNumPredict(512);
        ragProperties.setChatTemperature(0.1);
        ragProperties.setChatReadTimeoutMs(5000);

        concurrencyGate = new OllamaConcurrencyGate(ollamaProperties);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void generateAnswerPostsNonStreamingChatOptionsAndReturnsTrimmedContent() {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, 200, """
                    {
                      "model": "qwen2.5-coder:1.5b",
                      "message": {
                        "role": "assistant",
                        "content": "  Indexing runs asynchronously in RepositoryIndexingWorker [SOURCE 1].  "
                      },
                      "done": true
                    }
                    """);
        });
        server.start();

        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
        String answer = client.generateAnswer("System rules", "User question");

        assertEquals("Indexing runs asynchronously in RepositoryIndexingWorker [SOURCE 1].", answer);
        String payload = capturedBody.get();
        assertTrue(payload.contains("\"model\":\"qwen2.5-coder:1.5b\""));
        assertTrue(payload.contains("\"stream\":false"));
        assertTrue(payload.contains("\"num_ctx\":4096"));
        assertTrue(payload.contains("\"num_predict\":512"));
        assertTrue(payload.contains("\"temperature\":0.1"));
        assertTrue(payload.contains("\"role\":\"system\""));
        assertTrue(payload.contains("\"role\":\"user\""));
    }

    @Test
    void marksReadTimeoutAsTimeoutAndReleasesConcurrencyPermit() throws InterruptedException {
        ragProperties.setChatReadTimeoutMs(1000);
        server.createContext("/api/chat", exchange -> {
            try {
                Thread.sleep(1600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            sendJson(exchange, 200, """
                    {"model":"qwen2.5-coder:1.5b","message":{"role":"assistant","content":"late"},"done":true}
                    """);
        });
        server.start();

        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
        OllamaGenerationException ex = assertThrows(
                OllamaGenerationException.class,
                () -> client.generateAnswer("sys", "user")
        );
        assertTrue(ex.isTimeout());

        // Permit must still be released cleanly after timeout
        concurrencyGate.acquire();
        concurrencyGate.release();
    }

    @Test
    void treatsBlankContentAndHttpErrorsAsNonTimeoutGenerationFailures() {
        server.createContext("/api/chat", exchange -> sendJson(exchange, 500, """
                {"error":"model load error"}
                """));
        server.start();

        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
        OllamaGenerationException httpEx = assertThrows(
                OllamaGenerationException.class,
                () -> client.generateAnswer("sys", "user")
        );
        assertFalse(httpEx.isTimeout());
        assertTrue(httpEx.getMessage().contains("500"));
    }

    @Test
    void multiTurnPreservesMessageOrderRolesOptionsAndSharedConcurrencyGate() throws InterruptedException {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        server.createContext("/api/chat", exchange -> {
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sendJson(exchange, 200, """
                    {
                      "model": "qwen2.5-coder:1.5b",
                      "message": {
                        "role": "assistant",
                        "content": "  SecurityConfig configures the filter chain [SOURCE 1].  "
                      },
                      "done": true
                    }
                    """);
        });
        server.start();

        OllamaConcurrencyGate gateSpy = spy(concurrencyGate);
        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, gateSpy);

        List<ChatMessage> messages = List.of(
                ChatMessage.system("System grounding rules"),
                ChatMessage.user("Explain authentication."),
                ChatMessage.assistant("Authentication uses GitHub OAuth2."),
                ChatMessage.user("Which class handles it?")
        );

        String answer = client.generateAnswer(messages);

        assertEquals("SecurityConfig configures the filter chain [SOURCE 1].", answer);
        verify(gateSpy).acquire();
        verify(gateSpy).release();

        String payload = capturedBody.get();
        assertTrue(payload.contains("\"model\":\"qwen2.5-coder:1.5b\""));
        assertTrue(payload.contains("\"stream\":false"));
        assertTrue(payload.contains("\"num_ctx\":4096"));
        assertTrue(payload.contains("\"num_predict\":512"));
        assertTrue(payload.contains("\"temperature\":0.1"));

        int idxSystem = payload.indexOf("{\"role\":\"system\",\"content\":\"System grounding rules\"}");
        int idxFirstUser = payload.indexOf("{\"role\":\"user\",\"content\":\"Explain authentication.\"}");
        int idxAssistant = payload.indexOf("{\"role\":\"assistant\",\"content\":\"Authentication uses GitHub OAuth2.\"}");
        int idxSecondUser = payload.indexOf("{\"role\":\"user\",\"content\":\"Which class handles it?\"}");
        assertTrue(idxSystem > 0);
        assertTrue(idxSystem < idxFirstUser);
        assertTrue(idxFirstUser < idxAssistant);
        assertTrue(idxAssistant < idxSecondUser);
    }

    @Test
    void validatesChatMessageRolesContentAndMessageListBeforeHttp() {
        AtomicInteger callCount = new AtomicInteger();
        server.createContext("/api/chat", exchange -> {
            callCount.incrementAndGet();
            sendJson(exchange, 200, "{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}");
        });
        server.start();

        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);

        assertThrows(IllegalArgumentException.class, () -> new ChatMessage("tool", "hello"));
        assertThrows(IllegalArgumentException.class, () -> new ChatMessage("SYSTEM", "hello"));
        assertThrows(IllegalArgumentException.class, () -> new ChatMessage(null, "hello"));
        assertThrows(IllegalArgumentException.class, () -> ChatMessage.user("   "));
        assertThrows(IllegalArgumentException.class, () -> ChatMessage.assistant(null));

        assertThrows(IllegalArgumentException.class, () -> client.generateAnswer(null));
        assertThrows(IllegalArgumentException.class, () -> client.generateAnswer(List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> client.generateAnswer(Arrays.asList(ChatMessage.system("sys"), null)));
        assertEquals(0, callCount.get());
    }

    @Test
    void rejectsBlankOrNullAssistantPayloadAndClassifiesMultiTurnTimeout() {
        server.createContext("/api/chat", exchange -> sendJson(exchange, 200, """
                {"model":"qwen2.5-coder:1.5b","message":{"role":"assistant","content":"   "},"done":true}
                """));
        server.start();

        OllamaChatClient client = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
        OllamaGenerationException blankEx = assertThrows(
                OllamaGenerationException.class,
                () -> client.generateAnswer(List.of(ChatMessage.system("sys"), ChatMessage.user("hi")))
        );
        assertFalse(blankEx.isTimeout());
        server.stop(0);

        // Verify multi-turn read timeout classification
        ragProperties.setChatReadTimeoutMs(1000);
        OllamaChatClient timeoutClient = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
        try {
            HttpServer slowServer = HttpServer.create(new InetSocketAddress(0), 0);
            ollamaProperties.setBaseUrl("http://localhost:" + slowServer.getAddress().getPort());
            timeoutClient = new OllamaChatClient(ollamaProperties, ragProperties, concurrencyGate);
            slowServer.createContext("/api/chat", exchange -> {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                sendJson(exchange, 200, "{\"message\":{\"role\":\"assistant\",\"content\":\"late\"}}");
            });
            slowServer.start();
            try {
                OllamaChatClient activeTimeoutClient = timeoutClient;
                OllamaGenerationException timeoutEx = assertThrows(
                        OllamaGenerationException.class,
                        () -> activeTimeoutClient.generateAnswer(List.of(
                                ChatMessage.system("sys"),
                                ChatMessage.user("q1"),
                                ChatMessage.assistant("a1"),
                                ChatMessage.user("q2")
                        ))
                );
                assertTrue(timeoutEx.isTimeout());
            } finally {
                slowServer.stop(0);
            }
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }

    private void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
