package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexedFile;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.EmbeddingException;
import com.example.Git_RAG.repository.CodeChunkStore;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
class RepositoryIndexingWorkerTest {

    @Autowired
    private RepositoryIndexingWorker worker;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @MockitoBean
    private GitHubService gitHubService;

    @MockitoBean
    private CodeChunkStore codeChunkStore;

    @MockitoBean
    private OllamaEmbeddingClient ollamaEmbeddingClient;

    @MockitoBean
    private EmbeddingService embeddingService;

    private User alice;
    private ConnectedRepository repo;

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
                "gho_alice_secret"
        );

        repo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(alice)
                .githubRepoId(501L)
                .name("git-rag")
                .fullName("alice/git-rag")
                .description("AI assistant")
                .htmlUrl("https://github.com/alice/git-rag")
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .language("Java")
                .githubUpdatedAt(Instant.parse("2026-02-01T10:00:00Z"))
                .indexingStatus(IndexingStatus.INDEXING)
                .build());

        doNothing().when(ollamaEmbeddingClient).ensureModelAvailable();
        when(embeddingService.embedChunks(anyList())).thenAnswer(invocation -> {
            List<CodeChunkCandidate> raw = invocation.getArgument(0);
            return raw.stream().map(c -> new EmbeddedCodeChunk(c, constantVector(0.25f))).toList();
        });
    }

    @Test
    void indexesFilesAndSkipsUnchangedEmbeddedFilesWhileCleaningDeletedFiles() {
        GitHubService.RepositoryTreeSnapshot firstSnapshot = new GitHubService.RepositoryTreeSnapshot(
                "commit-1",
                List.of(
                        new GitHubService.GitTreeBlob("src/App.java", "sha-app-v1", 40L),
                        new GitHubService.GitTreeBlob("README.md", "sha-readme-v1", 20L),
                        new GitHubService.GitTreeBlob(".env", "sha-env", 15L)
                ),
                false
        );

        when(codeChunkStore.findFileIdsWithChunksForRepository(repo.getId())).thenReturn(Set.of());
        when(gitHubService.fetchRepositoryTree(alice.getId(), "alice/git-rag", "main"))
                .thenReturn(firstSnapshot);
        when(gitHubService.fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-app-v1"))
                .thenReturn(Optional.of("public class App { void run() {} }"));
        when(gitHubService.fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-readme-v1"))
                .thenReturn(Optional.of("# Git_RAG"));

        worker.executeIndexing(repo.getId(), alice.getId());

        ConnectedRepository indexed = connectedRepositoryRepository.findById(repo.getId()).orElseThrow();
        assertEquals(IndexingStatus.INDEXED, indexed.getIndexingStatus());
        assertEquals("commit-1", indexed.getLastIndexedCommitSha());
        assertNull(indexed.getIndexingError());

        List<IndexedFile> files = indexedFileRepository.findAllByConnectedRepositoryIdOrderByFilePathAsc(repo.getId());
        assertEquals(2, files.size());
        IndexedFile readmeFile = files.get(0);
        IndexedFile appFile = files.get(1);

        verify(codeChunkStore).replaceChunksForFile(eq(appFile.getId()), anyList());
        verify(codeChunkStore).replaceChunksForFile(eq(readmeFile.getId()), anyList());

        // Second run: App.java unchanged (with chunks present), README.md deleted, helper.py added
        when(codeChunkStore.findFileIdsWithChunksForRepository(repo.getId()))
                .thenReturn(Set.of(appFile.getId(), readmeFile.getId()));

        GitHubService.RepositoryTreeSnapshot secondSnapshot = new GitHubService.RepositoryTreeSnapshot(
                "commit-2",
                List.of(
                        new GitHubService.GitTreeBlob("src/App.java", "sha-app-v1", 40L),
                        new GitHubService.GitTreeBlob("scripts/helper.py", "sha-py-v1", 25L)
                ),
                false
        );
        when(gitHubService.fetchRepositoryTree(alice.getId(), "alice/git-rag", "main"))
                .thenReturn(secondSnapshot);
        when(gitHubService.fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-py-v1"))
                .thenReturn(Optional.of("print('hi')"));

        worker.executeIndexing(repo.getId(), alice.getId());

        verify(gitHubService, times(1)).fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-app-v1");
        verify(codeChunkStore, times(1)).replaceChunksForFile(eq(appFile.getId()), anyList());

        ConnectedRepository reindexed = connectedRepositoryRepository.findById(repo.getId()).orElseThrow();
        assertEquals("commit-2", reindexed.getLastIndexedCommitSha());

        List<IndexedFile> updatedFiles =
                indexedFileRepository.findAllByConnectedRepositoryIdOrderByFilePathAsc(repo.getId());
        assertEquals(2, updatedFiles.size());
        assertEquals("scripts/helper.py", updatedFiles.get(0).getFilePath());
        assertEquals("src/App.java", updatedFiles.get(1).getFilePath());
    }

    @Test
    void backfillsPhase1FilesAndRecoversFromPartialOllamaFailureWithoutReEmbeddingCompletedFiles() {
        IndexedFile phase1File = indexedFileRepository.save(IndexedFile.builder()
                .connectedRepository(repo)
                .filePath("a.py")
                .fileName("a.py")
                .fileExtension("py")
                .fileSize(15L)
                .githubBlobSha("sha-a")
                .language("Python")
                .content("print('a')")
                .build());

        GitHubService.RepositoryTreeSnapshot snapshot = new GitHubService.RepositoryTreeSnapshot(
                "commit-partial",
                List.of(
                        new GitHubService.GitTreeBlob("a.py", "sha-a", 15L),
                        new GitHubService.GitTreeBlob("b.py", "sha-b", 15L)
                ),
                false
        );

        when(gitHubService.fetchRepositoryTree(alice.getId(), "alice/git-rag", "main"))
                .thenReturn(snapshot);
        when(codeChunkStore.findFileIdsWithChunksForRepository(repo.getId())).thenReturn(Set.of());
        when(gitHubService.fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-b"))
                .thenReturn(Optional.of("print('b')"));

        doAnswer(invocation -> {
            List<CodeChunkCandidate> raw = invocation.getArgument(0);
            if (!raw.isEmpty() && "b.py".equals(raw.getFirst().filePath())) {
                throw new EmbeddingException("Ollama connection refused");
            }
            return raw.stream().map(c -> new EmbeddedCodeChunk(c, constantVector(0.3f))).toList();
        }).when(embeddingService).embedChunks(anyList());

        worker.executeIndexing(repo.getId(), alice.getId());

        // a.py reused existing content (no GitHub blob fetch) and committed its chunks; b.py failed
        verify(gitHubService, never()).fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-a");
        verify(codeChunkStore, times(1)).replaceChunksForFile(eq(phase1File.getId()), anyList());

        ConnectedRepository failed = connectedRepositoryRepository.findById(repo.getId()).orElseThrow();
        assertEquals(IndexingStatus.FAILED, failed.getIndexingStatus());
        assertNull(failed.getLastIndexedCommitSha());
        assertNotNull(failed.getIndexingError());
        assertEquals(1, indexedFileRepository.countByConnectedRepositoryId(repo.getId()));

        // Retry: a.py now has chunks so it is skipped; b.py succeeds and repository becomes INDEXED
        when(codeChunkStore.findFileIdsWithChunksForRepository(repo.getId()))
                .thenReturn(Set.of(phase1File.getId()));
        doAnswer(invocation -> {
            List<CodeChunkCandidate> raw = invocation.getArgument(0);
            return raw.stream().map(c -> new EmbeddedCodeChunk(c, constantVector(0.3f))).toList();
        }).when(embeddingService).embedChunks(anyList());

        worker.executeIndexing(repo.getId(), alice.getId());

        verify(codeChunkStore, times(1)).replaceChunksForFile(eq(phase1File.getId()), anyList());
        assertEquals(2, indexedFileRepository.countByConnectedRepositoryId(repo.getId()));
        ConnectedRepository recovered = connectedRepositoryRepository.findById(repo.getId()).orElseThrow();
        assertEquals(IndexingStatus.INDEXED, recovered.getIndexingStatus());
        assertEquals("commit-partial", recovered.getLastIndexedCommitSha());
    }

    @Test
    void rollsBackIndexedFileUpdateWhenChunkPersistenceFails() {
        IndexedFile existing = indexedFileRepository.save(IndexedFile.builder()
                .connectedRepository(repo)
                .filePath("src/App.java")
                .fileName("App.java")
                .fileExtension("java")
                .fileSize(20L)
                .githubBlobSha("sha-old")
                .language("Java")
                .content("class App { int v = 1; }")
                .build());

        GitHubService.RepositoryTreeSnapshot snapshot = new GitHubService.RepositoryTreeSnapshot(
                "commit-rollback",
                List.of(new GitHubService.GitTreeBlob("src/App.java", "sha-new", 30L)),
                false
        );

        when(gitHubService.fetchRepositoryTree(alice.getId(), "alice/git-rag", "main"))
                .thenReturn(snapshot);
        when(codeChunkStore.findFileIdsWithChunksForRepository(repo.getId()))
                .thenReturn(Set.of(existing.getId()));
        when(gitHubService.fetchTextBlobContent(alice.getId(), "alice/git-rag", "sha-new"))
                .thenReturn(Optional.of("class App { int v = 2; }"));

        doThrow(new IllegalStateException("Simulated pgvector failure"))
                .when(codeChunkStore).replaceChunksForFile(anyLong(), anyList());

        worker.executeIndexing(repo.getId(), alice.getId());

        IndexedFile afterRollback = indexedFileRepository.findById(existing.getId()).orElseThrow();
        assertEquals("sha-old", afterRollback.getGithubBlobSha());
        assertEquals("class App { int v = 1; }", afterRollback.getContent());

        ConnectedRepository failed = connectedRepositoryRepository.findById(repo.getId()).orElseThrow();
        assertEquals(IndexingStatus.FAILED, failed.getIndexingStatus());
    }

    private float[] constantVector(float value) {
        float[] v = new float[768];
        for (int i = 0; i < v.length; i++) {
            v[i] = value;
        }
        return v;
    }
}
