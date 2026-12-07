package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.OllamaGenerationException;
import com.example.Git_RAG.repository.CodeChunkStore;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.ConversationMessageRepository;
import com.example.Git_RAG.repository.ConversationRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.EmbeddingService;
import com.example.Git_RAG.service.OllamaChatClient;
import com.example.Git_RAG.service.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ConversationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationMessageRepository conversationMessageRepository;

    @MockitoBean
    private CodeChunkStore codeChunkStore;

    @MockitoBean
    private EmbeddingService embeddingService;

    @MockitoBean
    private OllamaChatClient ollamaChatClient;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    private User alice;
    private User bob;
    private ConnectedRepository aliceIndexedRepo;
    private ConnectedRepository aliceUnindexedRepo;
    private ConnectedRepository bobIndexedRepo;

    @BeforeEach
    void setUp() {
        cleanDatabase();

        alice = userService.upsertGitHubUser(
                4001L, "alice-conv", "Alice Conv", "alice-conv@example.com", null, "gho_alice_conv"
        );
        bob = userService.upsertGitHubUser(
                4002L, "bob-conv", "Bob Conv", "bob-conv@example.com", null, "gho_bob_conv"
        );

        aliceIndexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(951L)
                .name("conv-demo")
                .fullName("alice/conv-demo")
                .htmlUrl("https://github.com/alice/conv-demo")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.INDEXED)
                .lastIndexedCommitSha("sha-conv-1")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        aliceUnindexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(952L)
                .name("conv-unindexed")
                .fullName("alice/conv-unindexed")
                .htmlUrl("https://github.com/alice/conv-unindexed")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.NOT_INDEXED)
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        bobIndexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(bob)
                .githubRepoId(953L)
                .name("bob-conv")
                .fullName("bob/bob-conv")
                .htmlUrl("https://github.com/bob/bob-conv")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PRIVATE)
                .indexingStatus(IndexingStatus.INDEXED)
                .lastIndexedCommitSha("sha-bob-conv")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());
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
    void supportsFullConversationLifecycleAndFollowUpQuestions() throws Exception {
        MvcResult createResult = mockMvc.perform(post("/api/connected-repositories/{id}/conversations", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Auth exploration"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.repositoryId").value(aliceIndexedRepo.getId()))
                .andExpect(jsonPath("$.title").value("Auth exploration"))
                .andReturn();

        JsonNode createdJson = jsonMapper.readTree(createResult.getResponse().getContentAsString());
        long conversationId = createdJson.get("id").asLong();

        mockMvc.perform(get("/api/connected-repositories/{id}/conversations", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(conversationId));

        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        float[] queryVec = new float[768];
        queryVec[0] = 0.5f;
        when(embeddingService.embedQuery(anyString())).thenReturn(queryVec);
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        1L, 10L, "SecurityConfig.java", "Java", 0, 40, 60,
                        "public class SecurityConfig {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyList()))
                .thenReturn("SecurityConfig handles OAuth2 security [SOURCE 1].");

        mockMvc.perform(post("/api/connected-repositories/{id}/conversations/{convId}/messages",
                        aliceIndexedRepo.getId(), conversationId)
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Which class handles auth?","topK":3}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.sufficientContext").value(true))
                .andExpect(jsonPath("$.userSequenceNumber").value(1))
                .andExpect(jsonPath("$.assistantSequenceNumber").value(2))
                .andExpect(jsonPath("$.sources[0].filePath").value("SecurityConfig.java"));

        mockMvc.perform(get("/api/connected-repositories/{id}/conversations/{convId}",
                        aliceIndexedRepo.getId(), conversationId)
                        .with(oauth2Login().oauth2User(principalFor(alice))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"));

        mockMvc.perform(delete("/api/connected-repositories/{id}/conversations/{convId}",
                        aliceIndexedRepo.getId(), conversationId)
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Conversation deleted."));
    }

    @Test
    void enforcesAuthCsrfOwnershipAndErrorMappings() throws Exception {
        // 401 unauthenticated
        mockMvc.perform(get("/api/connected-repositories/{id}/conversations", aliceIndexedRepo.getId()))
                .andExpect(status().isUnauthorized());

        // 403 missing CSRF on POST
        mockMvc.perform(post("/api/connected-repositories/{id}/conversations", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice))))
                .andExpect(status().isForbidden());

        // 403 cross-user repository access
        mockMvc.perform(post("/api/connected-repositories/{id}/conversations", bobIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        // 409 Conflict sending message to NOT_INDEXED repository
        MvcResult unindexedConvResult = mockMvc.perform(post("/api/connected-repositories/{id}/conversations", aliceUnindexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andReturn();
        long unindexedConvId = jsonMapper.readTree(unindexedConvResult.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(post("/api/connected-repositories/{id}/conversations/{convId}/messages",
                        aliceUnindexedRepo.getId(), unindexedConvId)
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Explain repository"}
                                """))
                .andExpect(status().isConflict());

        // 504 Gateway Timeout on Ollama timeout preserves empty message history
        MvcResult indexedConvResult = mockMvc.perform(post("/api/connected-repositories/{id}/conversations", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andReturn();
        long indexedConvId = jsonMapper.readTree(indexedConvResult.getResponse().getContentAsString()).get("id").asLong();

        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery(anyString())).thenReturn(new float[768]);
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        1L, 10L, "App.java", "Java", 0, 1, 5, "class App {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyList()))
                .thenThrow(new OllamaGenerationException("Timed out", true, null));

        mockMvc.perform(post("/api/connected-repositories/{id}/conversations/{convId}/messages",
                        aliceIndexedRepo.getId(), indexedConvId)
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Explain App"}
                                """))
                .andExpect(status().isGatewayTimeout());

        mockMvc.perform(get("/api/connected-repositories/{id}/conversations/{convId}",
                        aliceIndexedRepo.getId(), indexedConvId)
                        .with(oauth2Login().oauth2User(principalFor(alice))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(0));
    }

    private GitHubUserPrincipal principalFor(User user) {
        return new GitHubUserPrincipal(
                user.getId(),
                user.getGithubId(),
                user.getUsername(),
                Map.of("id", user.getGithubId(), "login", user.getUsername()),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );
    }
}
