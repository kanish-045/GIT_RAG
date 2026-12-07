package com.example.Git_RAG.service;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.exception.EmbeddingException;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * HTTP client for local Ollama embedding generation via POST /api/embed.
 */
@Service
public class OllamaEmbeddingClient {

    private final OllamaProperties properties;
    private final RestClient restClient;
    private final OllamaConcurrencyGate concurrencyGate;

    public OllamaEmbeddingClient(OllamaProperties properties) {
        this(properties, new OllamaConcurrencyGate(properties));
    }

    @Autowired
    public OllamaEmbeddingClient(OllamaProperties properties, OllamaConcurrencyGate concurrencyGate) {
        this.properties = properties;
        this.concurrencyGate = concurrencyGate;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(Math.max(500, properties.getConnectTimeoutMs())));
        requestFactory.setReadTimeout(Duration.ofMillis(Math.max(1000, properties.getReadTimeoutMs())));

        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    /**
     * Verifies that Ollama is reachable locally and the configured embedding model is installed.
     */
    public void ensureModelAvailable() {
        ensureModelAvailable(properties.getEmbeddingModel());
    }

    /**
     * Verifies that Ollama is reachable locally and the specified model is installed.
     */
    public void ensureModelAvailable(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            throw new EmbeddingException("Configured Ollama model name must not be blank.");
        }
        try {
            OllamaTagsResponse tags = restClient.get()
                    .uri("/api/tags")
                    .retrieve()
                    .body(OllamaTagsResponse.class);

            if (tags == null || tags.models() == null) {
                throw new EmbeddingException(
                        "Local Ollama at " + properties.getBaseUrl() + " returned an empty model list."
                );
            }

            String configured = modelName.trim().toLowerCase(Locale.ROOT);
            boolean present = tags.models().stream().anyMatch(m -> matchesModelName(m, configured));
            if (!present) {
                throw new EmbeddingException(
                        "Ollama model '" + modelName
                                + "' is not available locally. Run: ollama pull " + modelName
                );
            }
        } catch (EmbeddingException ex) {
            throw ex;
        } catch (RestClientException ex) {
            boolean timeout = OllamaConcurrencyGate.isTimeoutCause(ex);
            throw new EmbeddingException(
                    "Local Ollama service is unavailable at " + properties.getBaseUrl()
                            + ". Ensure Ollama is running locally.",
                    false,
                    timeout,
                    ex
            );
        }
    }

    /**
     * Generates validated embeddings for a batch of formatted inputs using truncate=false.
     */
    public List<float[]> embedBatch(List<String> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }

        boolean acquired = false;
        try {
            concurrencyGate.acquire();
            acquired = true;

            OllamaEmbedRequest request = new OllamaEmbedRequest(
                    properties.getEmbeddingModel(),
                    inputs,
                    false
            );

            OllamaEmbedResponse response = restClient.post()
                    .uri("/api/embed")
                    .body(request)
                    .retrieve()
                    .body(OllamaEmbedResponse.class);

            return extractAndValidateVectors(response, inputs.size());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Interrupted while waiting for Ollama embedding slot.", ex);
        } catch (RestClientResponseException ex) {
            String responseBody = ex.getResponseBodyAsString();
            boolean isContextError = isContextLengthError(ex.getStatusCode().value(), responseBody);
            boolean timeout = ex.getStatusCode().value() == 504;
            String detail = (responseBody != null && !responseBody.isBlank())
                    ? responseBody
                    : ex.getStatusText();
            throw new EmbeddingException(
                    "Ollama /api/embed failed with HTTP " + ex.getStatusCode().value() + ": " + detail,
                    isContextError,
                    timeout,
                    ex
            );
        } catch (RestClientException ex) {
            boolean timeout = OllamaConcurrencyGate.isTimeoutCause(ex);
            throw new EmbeddingException(
                    "Failed to reach local Ollama at " + properties.getBaseUrl() + ": " + ex.getMessage(),
                    false,
                    timeout,
                    ex
            );
        } finally {
            if (acquired) {
                concurrencyGate.release();
            }
        }
    }

    private List<float[]> extractAndValidateVectors(OllamaEmbedResponse response, int expectedCount) {
        if (response == null || response.embeddings() == null) {
            throw new EmbeddingException("Ollama /api/embed returned a null embeddings payload.");
        }
        if (response.embeddings().size() != expectedCount) {
            throw new EmbeddingException(
                    "Ollama returned " + response.embeddings().size()
                            + " embeddings for a batch of " + expectedCount + " inputs."
            );
        }

        int expectedDimensions = properties.getExpectedDimensions();
        List<float[]> vectors = new ArrayList<>(expectedCount);

        for (int i = 0; i < response.embeddings().size(); i++) {
            List<Double> rawVector = response.embeddings().get(i);
            if (rawVector == null || rawVector.size() != expectedDimensions) {
                int actual = rawVector != null ? rawVector.size() : 0;
                throw new EmbeddingException(
                        "Invalid embedding dimension at batch index " + i
                                + ": expected " + expectedDimensions + ", got " + actual
                );
            }

            float[] vector = new float[expectedDimensions];
            for (int d = 0; d < expectedDimensions; d++) {
                Double value = rawVector.get(d);
                if (value == null || !Double.isFinite(value)) {
                    throw new EmbeddingException(
                            "Non-finite embedding value at batch index " + i + ", dimension " + d
                    );
                }
                float f = value.floatValue();
                if (!Float.isFinite(f)) {
                    throw new EmbeddingException(
                            "Float overflow in embedding at batch index " + i + ", dimension " + d
                    );
                }
                vector[d] = f;
            }
            vectors.add(vector);
        }

        return vectors;
    }

    private boolean matchesModelName(OllamaModelTag tag, String configuredLower) {
        if (tag == null) {
            return false;
        }
        return matchesCandidate(tag.name(), configuredLower) || matchesCandidate(tag.model(), configuredLower);
    }

    private boolean matchesCandidate(String actual, String configuredLower) {
        if (actual == null || actual.isBlank()) {
            return false;
        }
        String lower = actual.trim().toLowerCase(Locale.ROOT);
        return lower.equals(configuredLower) || lower.equals(configuredLower + ":latest");
    }

    private boolean isContextLengthError(int statusCode, String body) {
        if (statusCode != 400 && statusCode != 500) {
            return false;
        }
        if (body == null) {
            return false;
        }
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("context length")
                || lower.contains("exceeds")
                || lower.contains("too long")
                || lower.contains("num_ctx");
    }

    private record OllamaEmbedRequest(
            @JsonProperty("model") String model,
            @JsonProperty("input") List<String> input,
            @JsonProperty("truncate") boolean truncate
    ) {
    }

    private record OllamaEmbedResponse(
            @JsonProperty("model") String model,
            @JsonProperty("embeddings") List<List<Double>> embeddings
    ) {
    }

    private record OllamaTagsResponse(@JsonProperty("models") List<OllamaModelTag> models) {
    }

    private record OllamaModelTag(
            @JsonProperty("name") String name,
            @JsonProperty("model") String model
    ) {
    }
}
