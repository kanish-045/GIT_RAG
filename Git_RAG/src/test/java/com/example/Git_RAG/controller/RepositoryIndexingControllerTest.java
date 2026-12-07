package com.example.Git_RAG.controller;

import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexedFile;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.RepositoryIndexingWorker;
import com.example.Git_RAG.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepositoryIndexingControllerTest {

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
    private RepositoryIndexingWorker indexingWorker;

    private User alice;
    private User bob;
    private ConnectedRepository aliceRepo;
    private ConnectedRepository bobRepo;
    private IndexedFile aliceFile;
    private IndexedFile bobFile;

    @BeforeEach
    void setUp() {
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();

        alice = userService.upsertGitHubUser(
                1001L,
                "alice",
                "Alice",
                "alice@example.com",
                "https://avatars.githubusercontent.com/u/1001",
                "gho_alice_token"
        );
        bob = userService.upsertGitHubUser(
                2002L,
                "bob",
                "Bob",
                "bob@example.com",
                "https://avatars.githubusercontent.com/u/2002",
                "gho_bob_token"
        );

        aliceRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(501L)
                .name("alice-repo")
                .fullName("alice/alice-repo")
                .htmlUrl("https://github.com/alice/alice-repo")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.NOT_INDEXED)
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        bobRepo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(bob)
                .githubRepoId(601L)
                .name("bob-repo")
                .fullName("bob/bob-repo")
                .htmlUrl("https://github.com/bob/bob-repo")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PRIVATE)
                .indexingStatus(IndexingStatus.INDEXED)
                .lastIndexedCommitSha("bob-sha-1")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .build());

        aliceFile = indexedFileRepository.save(IndexedFile.builder()
                .connectedRepository(aliceRepo)
                .filePath("src/Main.java")
                .fileName("Main.java")
                .fileExtension("java")
                .fileSize(30L)
                .githubBlobSha("blob-alice-1")
                .language("Java")
                .content("public class Main {}")
                .build());

        bobFile = indexedFileRepository.save(IndexedFile.builder()
                .connectedRepository(bobRepo)
                .filePath("secret.py")
                .fileName("secret.py")
                .fileExtension("py")
                .fileSize(20L)
                .githubBlobSha("blob-bob-1")
                .language("Python")
                .content("print('bob')")
                .build());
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

    @Test
    void startsIndexingAndPreventsDuplicateConcurrentJobs() throws Exception {
        when(indexingWorker.runIndexingJob(aliceRepo.getId(), alice.getId()))
                .thenReturn(CompletableFuture.completedFuture(null));

        mockMvc.perform(post("/api/connected-repositories/{id}/index", aliceRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.connectedRepositoryId").value(aliceRepo.getId()))
                .andExpect(jsonPath("$.indexingStatus").value("INDEXING"));

        verify(indexingWorker).runIndexingJob(aliceRepo.getId(), alice.getId());

        // Second request while INDEXING must return 409 Conflict
        mockMvc.perform(post("/api/connected-repositories/{id}/index", aliceRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice)))
                        .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        mockMvc.perform(get("/api/connected-repositories/{id}/index/status", aliceRepo.getId())
                        .with(oauth2Login().oauth2User(principalFor(alice))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("INDEXING"));
    }

    @Test
    void enforcesUserIsolationAndFileOwnershipAcrossEndpoints() throws Exception {
        GitHubUserPrincipal alicePrincipal = principalFor(alice);
        GitHubUserPrincipal bobPrincipal = principalFor(bob);

        // Unauthenticated requests are rejected
        mockMvc.perform(get("/api/connected-repositories/{id}/files", aliceRepo.getId()))
                .andExpect(status().isUnauthorized());

        // Alice can list and inspect her own files
        mockMvc.perform(get("/api/connected-repositories/{id}/files", aliceRepo.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].filePath").value("src/Main.java"))
                .andExpect(jsonPath("$[0].content").doesNotExist());

        mockMvc.perform(get("/api/connected-repositories/{id}/files/{fileId}", aliceRepo.getId(), aliceFile.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("public class Main {}"));

        // Alice cannot access Bob's repository indexing or files
        mockMvc.perform(post("/api/connected-repositories/{id}/index", bobRepo.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/connected-repositories/{id}/index/status", bobRepo.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/connected-repositories/{id}/files", bobRepo.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/connected-repositories/{id}/files/{fileId}", bobRepo.getId(), bobFile.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isForbidden());

        // Alice cannot read Bob's fileId under Alice's repo id either
        mockMvc.perform(get("/api/connected-repositories/{id}/files/{fileId}", aliceRepo.getId(), bobFile.getId())
                        .with(oauth2Login().oauth2User(alicePrincipal)))
                .andExpect(status().isNotFound());

        // Bob cannot read Alice's files
        mockMvc.perform(get("/api/connected-repositories/{id}/files/{fileId}", aliceRepo.getId(), aliceFile.getId())
                        .with(oauth2Login().oauth2User(bobPrincipal)))
                .andExpect(status().isForbidden());
    }
}
