package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.ChatMessage;
import com.example.Git_RAG.exception.OllamaGenerationException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.List;

/**
 * Non-streaming HTTP client for local Ollama chat completion via POST /api/chat.
 */
@Service
public class OllamaChatClient {

    private final OllamaProperties ollamaProperties;
    private final RagProperties ragProperties;
    private final OllamaConcurrencyGate concurrencyGate;
    private final RestClient restClient;

    public OllamaChatClient(OllamaProperties ollamaProperties, RagProperties ragProperties) {
        this(ollamaProperties, ragProperties, new OllamaConcurrencyGate(ollamaProperties));
    }

    @Autowired
    public OllamaChatClient(
            OllamaProperties ollamaProperties,
            RagProperties ragProperties,
            OllamaConcurrencyGate concurrencyGate
    ) {
        this.ollamaProperties = ollamaProperties;
        this.ragProperties = ragProperties;
        this.concurrencyGate = concurrencyGate;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(Math.max(500, ollamaProperties.getConnectTimeoutMs())));
        requestFactory.setReadTimeout(Duration.ofMillis(Math.max(1000, ragProperties.getChatReadTimeoutMs())));

        this.restClient = RestClient.builder()
                .baseUrl(ollamaProperties.getBaseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    /**
     * Generates a single non-streaming chat completion using the configured local Ollama model.
     */
    public String generateAnswer(String systemPrompt, String userPrompt) {
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new IllegalArgumentException("systemPrompt must not be blank.");
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new IllegalArgumentException("userPrompt must not be blank.");
        }
        return generateAnswer(List.of(
                ChatMessage.system(systemPrompt),
                ChatMessage.user(userPrompt)
        ));
    }

    /**
     * Generates a non-streaming multi-turn chat completion sending all validated messages in order.
     */
    public String generateAnswer(List<ChatMessage> messages) {
        List<ChatMessage> validatedMessages = validateMessages(messages);

        boolean acquired = false;
        try {
            concurrencyGate.acquire();
            acquired = true;

            OllamaChatRequest request = new OllamaChatRequest(
                    ragProperties.getChatModel(),
                    validatedMessages,
                    false,
                    new OllamaChatOptions(
                            ragProperties.getChatNumCtx(),
                            ragProperties.getChatNumPredict(),
                            ragProperties.getChatTemperature()
                    )
            );

            OllamaChatResponse response = restClient.post()
                    .uri("/api/chat")
                    .body(request)
                    .retrieve()
                    .body(OllamaChatResponse.class);

            if (response == null
                    || response.message() == null
                    || response.message().content() == null
                    || response.message().content().isBlank()) {
                throw new OllamaGenerationException("Ollama /api/chat returned an empty or malformed response.");
            }

            return response.message().content().trim();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OllamaGenerationException("Interrupted while waiting for Ollama generation slot.", ex);
        } catch (RestClientResponseException ex) {
            boolean timeout = ex.getStatusCode().value() == 504;
            String body = ex.getResponseBodyAsString();
            String detail = (body != null && !body.isBlank()) ? body : ex.getStatusText();
            throw new OllamaGenerationException(
                    "Ollama /api/chat failed with HTTP " + ex.getStatusCode().value() + ": " + detail,
                    timeout,
                    ex
            );
        } catch (RestClientException ex) {
            boolean timeout = OllamaConcurrencyGate.isTimeoutCause(ex);
            String message = timeout
                    ? "Local Ollama chat generation timed out after " + ragProperties.getChatReadTimeoutMs() + " ms."
                    : "Failed to reach local Ollama at " + ollamaProperties.getBaseUrl() + ": " + ex.getMessage();
            throw new OllamaGenerationException(message, timeout, ex);
        } finally {
            if (acquired) {
                concurrencyGate.release();
            }
        }
    }

    private List<ChatMessage> validateMessages(List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty.");
        }
        for (ChatMessage message : messages) {
            if (message == null) {
                throw new IllegalArgumentException("messages must not contain null entries.");
            }
            new ChatMessage(message.role(), message.content());
        }
        return List.copyOf(messages);
    }

    private record OllamaChatRequest(
            @JsonProperty("model") String model,
            @JsonProperty("messages") List<ChatMessage> messages,
            @JsonProperty("stream") boolean stream,
            @JsonProperty("options") OllamaChatOptions options
    ) {
    }

    private record OllamaResponseMessage(
            @JsonProperty("role") String role,
            @JsonProperty("content") String content
    ) {
    }

    private record OllamaChatOptions(
            @JsonProperty("num_ctx") int numCtx,
            @JsonProperty("num_predict") int numPredict,
            @JsonProperty("temperature") double temperature
    ) {
    }

    private record OllamaChatResponse(
            @JsonProperty("model") String model,
            @JsonProperty("message") OllamaResponseMessage message,
            @JsonProperty("done") Boolean done
    ) {
    }
}
