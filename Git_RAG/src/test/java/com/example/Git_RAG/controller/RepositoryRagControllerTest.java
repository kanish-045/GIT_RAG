package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.EmbeddingException;
import com.example.Git_RAG.exception.OllamaGenerationException;
import com.example.Git_RAG.repository.CodeChunkStore;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.EmbeddingService;
import com.example.Git_RAG.service.OllamaChatClient;
import com.example.Git_RAG.service.UserService;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepositoryRagControllerTest {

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

    @MockitoBean
    private CodeChunkStore codeChunkStore;

    @MockitoBean
    private EmbeddingService embeddingService;

    @MockitoBean
    private OllamaChatClient ollamaChatClient;

    private User alice;
    private User bob;
    private ConnectedRepository aliceIndexedRepo;
    private ConnectedRepository aliceUnindexedRepo;
    private ConnectedRepository bobIndexedRepo;

    @BeforeEach
    void setUp() {
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();

        alice = userService.upsertGitHubUser(
                3001L,
                "alice-rag",
                "Alice Rag",
                "alice-rag@example.com",
                null,
                "gho_alice_rag"
        );
        bob = userService.upsertGitHubUser(
                3002L,
                "bob-rag",
                "Bob Rag",
                "bob-rag@example.com",
                null,
                "gho_bob_rag"
        );

        aliceIndexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(901L)
                .name("rag-demo")
                .fullName("alice/rag-demo")
                .htmlUrl("https://github.com/alice/rag-demo")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.INDEXED)
                .lastIndexedCommitSha("sha-1")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        aliceUnindexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(902L)
                .name("unindexed-demo")
                .fullName("alice/unindexed-demo")
                .htmlUrl("https://github.com/alice/unindexed-demo")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.NOT_INDEXED)
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        bobIndexedRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(bob)
                .githubRepoId(903L)
                .name("bob-secret")
                .fullName("bob/bob-secret")
                .htmlUrl("https://github.com/bob/bob-secret")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PRIVATE)
                .indexingStatus(IndexingStatus.INDEXED)
                .lastIndexedCommitSha("sha-bob")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());
    }

    @Test
    void returnsOkWithAnswerAndSourcesForAuthenticatedOwner() throws Exception {
        float[] queryVector = new float[768];
        queryVector[0] = 1.0f;

        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery("How does RagController work?")).thenReturn(queryVector);
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        11L, 21L, "src/RagController.java", "Java", 0, 10, 30,
                        "public class RagController {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyString(), anyString()))
                .thenReturn("RagController handles POST /ask [SOURCE 1].");

        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"How does RagController work?"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositoryId").value(aliceIndexedRepo.getId()))
                .andExpect(jsonPath("$.repositoryFullName").value("alice/rag-demo"))
                .andExpect(jsonPath("$.sufficientContext").value(true))
                .andExpect(jsonPath("$.answer").value("RagController handles POST /ask [SOURCE 1]."))
                .andExpect(jsonPath("$.sources[0].filePath").value("src/RagController.java"))
                .andExpect(jsonPath("$.sources[0].startLine").value(10));
    }

    @Test
    void enforcesAuthenticationCsrfAndOwnership() throws Exception {
        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Hello?"}
                                """))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Hello?"}
                                """))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/connected-repositories/{id}/ask", bobIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Can Alice read Bob's repo?"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void mapsBadRequestConflictServiceUnavailableAndGatewayTimeout() throws Exception {
        // 400 Bad Request on blank question
        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"   "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        // 409 Conflict when repository is NOT_INDEXED
        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceUnindexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Why is this not indexed?"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // 503 Service Unavailable when Ollama embedding service is unreachable
        when(codeChunkStore.hasChunksForRepository(aliceIndexedRepo.getId())).thenReturn(true);
        when(embeddingService.embedQuery("Check outage")).thenThrow(
                new EmbeddingException("Local Ollama service is unavailable", false, false, null)
        );
        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Check outage"}
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));

        // 504 Gateway Timeout when Ollama generation times out
        float[] queryVector = new float[768];
        queryVector[0] = 1.0f;
        when(embeddingService.embedQuery("Check timeout")).thenReturn(queryVector);
        when(codeChunkStore.findTopSimilarChunks(eq(aliceIndexedRepo.getId()), eq(alice.getId()), any(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        11L, 21L, "src/RagController.java", "Java", 0, 10, 30,
                        "public class RagController {}", 0.1, 0.9
                )));
        when(ollamaChatClient.generateAnswer(anyString(), anyString()))
                .thenThrow(new OllamaGenerationException("Timed out", true, null));

        mockMvc.perform(post("/api/connected-repositories/{id}/ask", aliceIndexedRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"Check timeout"}
                                """))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.status").value(504));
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
