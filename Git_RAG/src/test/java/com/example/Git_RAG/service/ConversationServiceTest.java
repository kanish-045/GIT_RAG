package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.AskRepositoryRequest;
import com.example.Git_RAG.dto.ChatMessage;
import com.example.Git_RAG.dto.ConversationDetailResponse;
import com.example.Git_RAG.dto.ConversationSummaryResponse;
import com.example.Git_RAG.dto.CreateConversationRequest;
import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.dto.SendConversationMessageResponse;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.MessageRole;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.exception.OllamaGenerationException;
import com.example.Git_RAG.exception.RepositoryNotIndexedException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.CodeChunkStore;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.ConversationMessageRepository;
import com.example.Git_RAG.repository.ConversationRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
class ConversationServiceTest {

    @Autowired
    private ConversationService conversationService;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationMessageRepository conversationMessageRepository;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @MockitoBean
    private CodeChunkStore codeChunkStore;

    @MockitoBean
    private EmbeddingService embeddingService;

    @MockitoBean
    private OllamaChatClient ollamaChatClient;

    private User alice;
    private User bob;
    private ConnectedRepository aliceIndexedRepo;
    private ConnectedRepository aliceOtherRepo;
    private ConnectedRepository aliceUnindexedRepo;
    private ConnectedRepository bobIndexedRepo;

    @BeforeEach
    void setUp() {
        cleanDatabase();

        alice = userService.upsertGitHubUser(
                1001L, "alice", "Alice", "alice@example.com", null, "gho_alice"
        );
        bob = userService.upsertGitHubUser(
                2002L, "bob", "Bob", "bob@example.com", null, "gho_bob"
        );

        aliceIndexedRepo = saveRepo(alice, 101L, "alice/indexed-repo", IndexingStatus.INDEXED);
        aliceOtherRepo = saveRepo(alice, 102L, "alice/other-repo", IndexingStatus.INDEXED);
        aliceUnindexedRepo = saveRepo(alice, 103L, "alice/unindexed-repo", IndexingStatus.NOT_INDEXED);
        bobIndexedRepo = saveRepo(bob, 201L, "bob/secret-repo", IndexingStatus.INDEXED);
    }

    @AfterEach
    void tearDown() {
        cleanDatabase();
    }

    private void cleanDatabase() {
        for (ConnectedRepository repo : connectedRepositoryRepository.findAll()) {
            conversationMessageRepository.deleteAllByConnectedRepositoryId(repo.getId());
            conversationRepository.deleteAllByConnectedRepositoryId(repo.getId());
        }
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void createsListsGetsAndDeletesConversationsStrictlyWithinUserAndRepoScope() throws Exception {
        ConversationSummaryResponse first = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), new CreateConversationRequest("   First   topic  ")
        );
        Thread.sleep(15);
        ConversationSummaryResponse second = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), null
        );
        conversationService.createConversation(
                alice.getId(), aliceOtherRepo.getId(), new CreateConversationRequest("Other repo chat")
        );
        conversationService.createConversation(
                bob.getId(), bobIndexedRepo.getId(), new CreateConversationRequest("Bob private chat")
        );

        assertEquals("First topic", first.title());
        assertEquals(ConversationService.DEFAULT_CONVERSATION_TITLE, second.title());

        List<ConversationSummaryResponse> aliceList =
                conversationService.listConversations(alice.getId(), aliceIndexedRepo.getId());
        assertEquals(2, aliceList.size());
        assertEquals(second.id(), aliceList.get(0).id());
        assertEquals(first.id(), aliceList.get(1).id());

        // Cross-user and cross-repo isolation
        assertThrows(ForbiddenException.class,
                () -> conversationService.listConversations(bob.getId(), aliceIndexedRepo.getId()));
        assertThrows(ForbiddenException.class,
                () -> conversationService.getConversation(bob.getId(), aliceIndexedRepo.getId(), first.id()));
        assertThrows(ResourceNotFoundException.class,
                () -> conversationService.getConversation(alice.getId(), aliceOtherRepo.getId(), first.id()));
        assertThrows(ResourceNotFoundException.class,
                () -> conversationService.deleteConversation(alice.getId(), aliceOtherRepo.getId(), first.id()));

        ConversationDetailResponse detail =
                conversationService.getConversation(alice.getId(), aliceIndexedRepo.getId(), first.id());
        assertEquals(first.id(), detail.id());
        assertTrue(detail.messages().isEmpty());

        conversationService.deleteConversation(alice.getId(), aliceIndexedRepo.getId(), first.id());
        assertEquals(1, conversationService.listConversations(alice.getId(), aliceIndexedRepo.getId()).size());
    }

    @Test
    void executesMultiTurnRagFlowWithQueryEnrichmentFreshRetrievalAndAtomicPersistence() {
        ConversationSummaryResponse conv = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), null
        );

        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        float[] vec1 = vector(0.2f);
        float[] vec2 = vector(0.8f);
        when(embeddingService.embedQuery(anyString())).thenReturn(vec1, vec2);

        RetrievedChunk authChunk = new RetrievedChunk(
                10L, 100L, "SecurityConfig.java", "Java", 0, 40, 80,
                "public SecurityFilterChain securityFilterChain(HttpSecurity http) {}", 0.12, 0.88
        );
        RetrievedChunk serviceChunk = new RetrievedChunk(
                11L, 101L, "CustomOAuth2UserService.java", "Java", 0, 15, 35,
                "public OAuth2User loadUser(OAuth2UserRequest request) {}", 0.15, 0.85
        );
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), eq(vec1), anyInt()))
                .thenReturn(List.of(authChunk));
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), eq(vec2), anyInt()))
                .thenReturn(List.of(serviceChunk));

        when(ollamaChatClient.generateAnswer(anyList()))
                .thenReturn("Authentication uses Spring Security and GitHub OAuth2 [SOURCE 1].")
                .thenReturn("CustomOAuth2UserService handles OAuth2 user loading [SOURCE 1].");

        SendConversationMessageResponse turn1 = conversationService.sendMessage(
                alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                new AskRepositoryRequest("  Explain authentication in this repository.  ")
        );
        assertTrue(turn1.sufficientContext());
        assertEquals(1, turn1.userSequenceNumber());
        assertEquals(2, turn1.assistantSequenceNumber());
        assertEquals(1, turn1.sources().size());

        SendConversationMessageResponse turn2 = conversationService.sendMessage(
                alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                new AskRepositoryRequest("Which class handles it?")
        );
        assertTrue(turn2.sufficientContext());
        assertEquals(3, turn2.userSequenceNumber());
        assertEquals(4, turn2.assistantSequenceNumber());

        ArgumentCaptor<String> queryCaptor = ArgumentCaptor.forClass(String.class);
        verify(embeddingService, times(2)).embedQuery(queryCaptor.capture());
        String enrichedSecondQuery = queryCaptor.getAllValues().get(1);
        assertTrue(enrichedSecondQuery.contains("Which class handles it?"));
        assertTrue(enrichedSecondQuery.contains("Explain authentication in this repository."));
        assertTrue(enrichedSecondQuery.contains("SecurityConfig.java"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> chatCaptor = ArgumentCaptor.forClass(List.class);
        verify(ollamaChatClient, times(2)).generateAnswer(chatCaptor.capture());
        List<ChatMessage> secondCallMessages = chatCaptor.getAllValues().get(1);
        assertEquals(4, secondCallMessages.size());
        assertEquals(ChatMessage.ROLE_SYSTEM, secondCallMessages.get(0).role());
        assertEquals(ChatMessage.ROLE_USER, secondCallMessages.get(1).role());
        assertEquals("Explain authentication in this repository.", secondCallMessages.get(1).content());
        assertEquals(ChatMessage.ROLE_ASSISTANT, secondCallMessages.get(2).role());
        assertEquals("Authentication uses Spring Security and GitHub OAuth2 [SOURCE 1].", secondCallMessages.get(2).content());
        assertEquals(ChatMessage.ROLE_USER, secondCallMessages.get(3).role());
        assertTrue(secondCallMessages.get(3).content().contains("CustomOAuth2UserService.java:15-35"));
        assertTrue(secondCallMessages.get(3).content().contains("Which class handles it?"));

        ConversationDetailResponse detail =
                conversationService.getConversation(alice.getId(), aliceIndexedRepo.getId(), conv.id());
        assertEquals("Explain authentication in this repository.", detail.title());
        assertEquals(4, detail.messages().size());
        assertEquals(MessageRole.USER, detail.messages().get(0).role());
        assertEquals(MessageRole.ASSISTANT, detail.messages().get(1).role());
        assertEquals("SecurityConfig.java", detail.messages().get(1).sources().getFirst().filePath());
    }

    @Test
    void persistsInsufficientContextTurnWithoutCallingOllamaAndRetainsInHistory() {
        ConversationSummaryResponse conv = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), new CreateConversationRequest("Custom title")
        );

        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery(anyString())).thenReturn(vector(0.3f));
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of());

        SendConversationMessageResponse resp = conversationService.sendMessage(
                alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                new AskRepositoryRequest("Does this repo have billing webhooks?")
        );

        assertFalse(resp.sufficientContext());
        assertTrue(resp.sources().isEmpty());
        assertEquals(RagQueryService.INSUFFICIENT_CONTEXT_MESSAGE, resp.answer());
        verifyNoInteractions(ollamaChatClient);

        ConversationDetailResponse detail =
                conversationService.getConversation(alice.getId(), aliceIndexedRepo.getId(), conv.id());
        assertEquals(2, detail.messages().size());
        assertEquals(Boolean.FALSE, detail.messages().get(1).sufficientContext());
        assertEquals("Custom title", detail.title());
    }

    @Test
    void persistsNeitherMessageOnOllamaFailureAndRejectsUnindexedRepository() {
        ConversationSummaryResponse unindexedConv = conversationService.createConversation(
                alice.getId(), aliceUnindexedRepo.getId(), null
        );
        assertThrows(RepositoryNotIndexedException.class, () -> conversationService.sendMessage(
                alice.getId(), aliceUnindexedRepo.getId(), unindexedConv.id(),
                new AskRepositoryRequest("Can I ask before indexing?")
        ));
        assertEquals(0L, conversationMessageRepository.countByConversationId(unindexedConv.id()));

        ConversationSummaryResponse conv = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), null
        );
        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery(anyString())).thenReturn(vector(0.5f));
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        1L, 10L, "App.java", "Java", 0, 1, 5, "class App {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyList()))
                .thenThrow(new OllamaGenerationException("Ollama timed out", true, null));

        assertThrows(OllamaGenerationException.class, () -> conversationService.sendMessage(
                alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                new AskRepositoryRequest("Explain App")
        ));
        assertEquals(0L, conversationMessageRepository.countByConversationId(conv.id()));
    }

    @Test
    void serializesConcurrentSendMessageRequestsWithDistinctSequenceNumbers() throws Exception {
        ConversationSummaryResponse conv = conversationService.createConversation(
                alice.getId(), aliceIndexedRepo.getId(), null
        );
        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery(anyString())).thenReturn(vector(0.4f));
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        1L, 10L, "App.java", "Java", 0, 1, 5, "class App {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyList())).thenReturn("Answer [SOURCE 1].");

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<SendConversationMessageResponse> task1 = () -> {
                startGate.await(5, TimeUnit.SECONDS);
                return conversationService.sendMessage(
                        alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                        new AskRepositoryRequest("Concurrent question one")
                );
            };
            Callable<SendConversationMessageResponse> task2 = () -> {
                startGate.await(5, TimeUnit.SECONDS);
                return conversationService.sendMessage(
                        alice.getId(), aliceIndexedRepo.getId(), conv.id(),
                        new AskRepositoryRequest("Concurrent question two")
                );
            };

            Future<SendConversationMessageResponse> f1 = executor.submit(task1);
            Future<SendConversationMessageResponse> f2 = executor.submit(task2);
            startGate.countDown();

            SendConversationMessageResponse r1 = f1.get(15, TimeUnit.SECONDS);
            SendConversationMessageResponse r2 = f2.get(15, TimeUnit.SECONDS);

            assertNotEquals(r1.userSequenceNumber(), r2.userSequenceNumber());
            assertNotEquals(r1.assistantSequenceNumber(), r2.assistantSequenceNumber());

            ConversationDetailResponse detail =
                    conversationService.getConversation(alice.getId(), aliceIndexedRepo.getId(), conv.id());
            assertEquals(4, detail.messages().size());
            assertEquals(List.of(1, 2, 3, 4), detail.messages().stream()
                    .map(m -> m.sequenceNumber())
                    .toList());
        } finally {
            executor.shutdownNow();
        }
    }

    private ConnectedRepository saveRepo(User owner, Long githubId, String fullName, IndexingStatus status) {
        return connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(owner)
                .githubRepoId(githubId)
                .name(fullName.substring(fullName.indexOf('/') + 1))
                .fullName(fullName)
                .htmlUrl("https://github.com/" + fullName)
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(status)
                .githubUpdatedAt(Instant.now())
                .build());
    }

    private float[] vector(float value) {
        float[] vec = new float[768];
        vec[0] = value;
        return vec;
    }
}
