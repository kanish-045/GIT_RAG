package com.example.Git_RAG.service;

import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.AskRepositoryRequest;
import com.example.Git_RAG.dto.AskRepositoryResponse;
import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.exception.RepositoryNotIndexedException;
import com.example.Git_RAG.repository.CodeChunkStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagQueryServiceTest {

    @Mock
    private ConnectedRepositoryService connectedRepositoryService;

    @Mock
    private CodeChunkStore codeChunkStore;

    @Mock
    private EmbeddingService embeddingService;

    @Mock
    private OllamaChatClient ollamaChatClient;

    private RagProperties ragProperties;
    private RagContextBuilder ragContextBuilder;
    private RagQueryService ragQueryService;

    @BeforeEach
    void setUp() {
        ragProperties = new RagProperties();
        ragProperties.setChatModel("qwen2.5-coder:1.5b");
        ragProperties.setTopK(5);
        ragProperties.setMaxTopK(10);
        ragProperties.setMinSimilarity(0.30);
        ragProperties.setMaxContextChars(9000);
        ragProperties.setMaxQuestionChars(2000);

        ragContextBuilder = new RagContextBuilder(ragProperties);
        ragQueryService = new RagQueryService(
                connectedRepositoryService,
                codeChunkStore,
                embeddingService,
                ragContextBuilder,
                ollamaChatClient,
                ragProperties
        );
    }

    @Test
    void asksGroundedQuestionFiltersBySimilarityAndReturnsMatchedCitations() {
        ConnectedRepository repo = repo(10L, "alice/demo", IndexingStatus.INDEXED);
        when(connectedRepositoryService.findOwnedRepository(1L, 10L)).thenReturn(repo);
        when(codeChunkStore.hasChunksForRepository(10L)).thenReturn(true);

        float[] queryVec = new float[]{0.1f, 0.2f};
        when(embeddingService.embedQuery("How is indexing started?")).thenReturn(queryVec);

        RetrievedChunk strongMatch = new RetrievedChunk(
                100L, 50L, "src/Service.java", "Java", 0, 12, 24,
                "public void startIndexing() {}", 0.15, 0.85
        );
        RetrievedChunk weakMatch = new RetrievedChunk(
                101L, 51L, "src/Other.java", "Java", 0, 1, 5,
                "public void unrelated() {}", 0.85, 0.15
        );
        when(codeChunkStore.findTopSimilarChunks(10L, 1L, queryVec, 5))
                .thenReturn(List.of(strongMatch, weakMatch));
        when(ollamaChatClient.generateAnswer(anyString(), anyString()))
                .thenReturn("Indexing starts via startIndexing() [SOURCE 1].");

        AskRepositoryResponse response = ragQueryService.askQuestion(
                1L,
                10L,
                new AskRepositoryRequest("  How is indexing started?  ")
        );

        assertTrue(response.sufficientContext());
        assertEquals(10L, response.repositoryId());
        assertEquals("alice/demo", response.repositoryFullName());
        assertEquals("How is indexing started?", response.question());
        assertEquals("qwen2.5-coder:1.5b", response.model());
        assertEquals("Indexing starts via startIndexing() [SOURCE 1].", response.answer());
        assertEquals(1, response.sources().size());
        assertEquals(100L, response.sources().getFirst().chunkId());

        ArgumentCaptor<String> userPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(ollamaChatClient).generateAnswer(anyString(), userPromptCaptor.capture());
        assertTrue(userPromptCaptor.getValue().contains("src/Service.java:12-24"));
        assertFalse(userPromptCaptor.getValue().contains("src/Other.java"));
    }

    @Test
    void shortCircuitsWithoutCallingLlmWhenRetrievalHasNoChunksAboveMinSimilarity() {
        ConnectedRepository repo = repo(10L, "alice/demo", IndexingStatus.INDEXED);
        when(connectedRepositoryService.findOwnedRepository(1L, 10L)).thenReturn(repo);
        when(codeChunkStore.hasChunksForRepository(10L)).thenReturn(true);

        float[] queryVec = new float[]{0.5f};
        when(embeddingService.embedQuery("Where is billing?")).thenReturn(queryVec);

        RetrievedChunk belowThreshold = new RetrievedChunk(
                101L, 51L, "src/Other.java", "Java", 0, 1, 5,
                "public void other() {}", 0.82, 0.18
        );
        when(codeChunkStore.findTopSimilarChunks(10L, 1L, queryVec, 5))
                .thenReturn(List.of(belowThreshold));

        AskRepositoryResponse response = ragQueryService.askQuestion(
                1L, 10L, new AskRepositoryRequest("Where is billing?")
        );

        assertFalse(response.sufficientContext());
        assertTrue(response.sources().isEmpty());
        assertEquals(RagQueryService.INSUFFICIENT_CONTEXT_MESSAGE, response.answer());
        verify(ollamaChatClient, never()).generateAnswer(anyString(), anyString());
    }

    @Test
    void shortCircuitsWithoutCallingLlmWhenNoChunkFitsContextBudget() {
        ragProperties.setMaxContextChars(20);
        ConnectedRepository repo = repo(10L, "alice/demo", IndexingStatus.INDEXED);
        when(connectedRepositoryService.findOwnedRepository(1L, 10L)).thenReturn(repo);
        when(codeChunkStore.hasChunksForRepository(10L)).thenReturn(true);

        float[] queryVec = new float[]{0.5f};
        when(embeddingService.embedQuery("Explain big method")).thenReturn(queryVec);
        RetrievedChunk hugeChunk = new RetrievedChunk(
                100L, 50L, "src/Huge.java", "Java", 0, 1, 100,
                "public void hugeMethod() { /* very long body */ }", 0.05, 0.95
        );
        when(codeChunkStore.findTopSimilarChunks(10L, 1L, queryVec, 5))
                .thenReturn(List.of(hugeChunk));

        AskRepositoryResponse response = ragQueryService.askQuestion(
                1L, 10L, new AskRepositoryRequest("Explain big method")
        );

        assertFalse(response.sufficientContext());
        assertTrue(response.sources().isEmpty());
        verify(ollamaChatClient, never()).generateAnswer(anyString(), anyString());
    }

    @Test
    void rejectsNotIndexedOrZeroChunkRepositoryWithConflictException() {
        ConnectedRepository unindexed = repo(10L, "alice/demo", IndexingStatus.NOT_INDEXED);
        when(connectedRepositoryService.findOwnedRepository(1L, 10L)).thenReturn(unindexed);

        assertThrows(
                RepositoryNotIndexedException.class,
                () -> ragQueryService.askQuestion(1L, 10L, new AskRepositoryRequest("What is this?"))
        );
        verify(embeddingService, never()).embedQuery(anyString());
        verify(ollamaChatClient, never()).generateAnswer(anyString(), anyString());

        ConnectedRepository indexedWithoutChunks = repo(10L, "alice/demo", IndexingStatus.INDEXED);
        when(connectedRepositoryService.findOwnedRepository(1L, 10L)).thenReturn(indexedWithoutChunks);
        when(codeChunkStore.hasChunksForRepository(10L)).thenReturn(false);

        assertThrows(
                RepositoryNotIndexedException.class,
                () -> ragQueryService.askQuestion(1L, 10L, new AskRepositoryRequest("What is this?"))
        );
        verify(embeddingService, never()).embedQuery(anyString());
    }

    @Test
    void validatesQuestionAndTopKBounds() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ragQueryService.askQuestion(1L, 10L, new AskRepositoryRequest("   "))
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> ragQueryService.askQuestion(1L, 10L, new AskRepositoryRequest("Valid?", 0))
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> ragQueryService.askQuestion(1L, 10L, new AskRepositoryRequest("Valid?", 99))
        );
        verify(codeChunkStore, never()).findTopSimilarChunks(anyLong(), anyLong(), any(), anyInt());
    }

    private ConnectedRepository repo(Long id, String fullName, IndexingStatus status) {
        return ConnectedRepository.builder()
                .id(id)
                .fullName(fullName)
                .indexingStatus(status)
                .build();
    }
}
