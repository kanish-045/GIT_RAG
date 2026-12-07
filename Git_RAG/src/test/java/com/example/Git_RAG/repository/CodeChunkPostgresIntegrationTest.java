package com.example.Git_RAG.repository;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.dto.PersistedCodeChunk;
import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexedFile;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.service.UserService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live PostgreSQL + pgvector integration test for insertion, retrieval, and cascade deletion
 * of vector(768) embeddings in code_chunks. Runs when DB_PASSWORD is supplied.
 */
@Tag("postgres")
@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@SpringBootTest
@TestPropertySource(properties = {
        "spring.security.oauth2.client.registration.github.client-id=pg-test-client-id",
        "spring.security.oauth2.client.registration.github.client-secret=pg-test-client-secret",
        "app.security.token-encryption-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
class CodeChunkPostgresIntegrationTest {

    @Autowired
    private CodeChunkJdbcRepository codeChunkJdbcRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private OllamaProperties ollamaProperties;

    @Test
    void insertsRetrievesAndCascadeDeletesVector768InPostgreSql() {
        long uniqueGithubId = System.nanoTime();
        User testUser = userService.upsertGitHubUser(
                uniqueGithubId,
                "pgvector-test-" + uniqueGithubId,
                "PG Test",
                null,
                null,
                "gho_pg_test_token"
        );

        ConnectedRepository repo = null;
        IndexedFile file = null;
        try {
            repo = connectedRepositoryRepository.save(ConnectedRepository.builder()
                    .user(testUser)
                    .githubRepoId(uniqueGithubId)
                    .name("pg-test-repo")
                    .fullName("test/pg-test-repo")
                    .htmlUrl("https://github.com/test/pg-test-repo")
                    .defaultBranch("main")
                    .visibility(RepositoryVisibility.PUBLIC)
                    .indexingStatus(IndexingStatus.INDEXED)
                    .githubUpdatedAt(Instant.now())
                    .build());

            file = indexedFileRepository.save(IndexedFile.builder()
                    .connectedRepository(repo)
                    .filePath("src/Test.java")
                    .fileName("Test.java")
                    .fileExtension("java")
                    .fileSize(24L)
                    .githubBlobSha("sha-pg-1")
                    .language("Java")
                    .content("public class Test {}")
                    .build());

            int dims = ollamaProperties.getExpectedDimensions();
            float[] closestVector = basisVector(dims, 0);
            float[] diagonalVector = new float[dims];
            diagonalVector[0] = 0.7f;
            diagonalVector[1] = 0.7f;
            float[] orthogonalVector = basisVector(dims, 1);

            EmbeddedCodeChunk chunkClosest = new EmbeddedCodeChunk(
                    new CodeChunkCandidate(
                            "src/Test.java",
                            "CLASS_HEADER",
                            "Test",
                            1,
                            3,
                            "public class Test {}",
                            0,
                            "Java",
                            "sha-pg-1"
                    ),
                    closestVector
            );
            EmbeddedCodeChunk chunkDiagonal = new EmbeddedCodeChunk(
                    new CodeChunkCandidate(
                            "src/Test.java",
                            "METHOD",
                            "Test.helper",
                            4,
                            7,
                            "void helper() {}",
                            1,
                            "Java",
                            "sha-pg-1"
                    ),
                    diagonalVector
            );
            EmbeddedCodeChunk chunkOrthogonal = new EmbeddedCodeChunk(
                    new CodeChunkCandidate(
                            "src/Test.java",
                            "METHOD",
                            "Test.other",
                            8,
                            11,
                            "void other() {}",
                            2,
                            "Java",
                            "sha-pg-1"
                    ),
                    orthogonalVector
            );

            codeChunkJdbcRepository.replaceChunksForFile(
                    file.getId(),
                    List.of(chunkOrthogonal, chunkClosest, chunkDiagonal)
            );

            assertTrue(codeChunkJdbcRepository.hasChunksForRepository(repo.getId()));

            Set<Long> fileIds = codeChunkJdbcRepository.findFileIdsWithChunksForRepository(repo.getId());
            assertTrue(fileIds.contains(file.getId()));

            List<PersistedCodeChunk> persisted = codeChunkJdbcRepository.findByIndexedFileId(file.getId());
            assertEquals(3, persisted.size());
            assertEquals("public class Test {}", persisted.get(0).content());
            assertEquals(dims, persisted.get(0).embedding().length);
            assertEquals(1.0f, persisted.get(0).embedding()[0], 1e-5f);
            assertEquals("void other() {}", persisted.get(2).content());
            assertEquals(1.0f, persisted.get(2).embedding()[1], 1e-5f);

            // Verify pgvector cosine distance ordering and repository + user scoping
            List<RetrievedChunk> ranked = codeChunkJdbcRepository.findTopSimilarChunks(
                    repo.getId(),
                    testUser.getId(),
                    basisVector(dims, 0),
                    2
            );
            assertEquals(2, ranked.size());
            assertEquals("public class Test {}", ranked.get(0).content());
            assertEquals("void helper() {}", ranked.get(1).content());
            assertTrue(ranked.get(0).similarity() > ranked.get(1).similarity());
            assertTrue(ranked.get(0).cosineDistance() < ranked.get(1).cosineDistance());

            // Another user ID must not receive any chunks from this repository
            assertTrue(codeChunkJdbcRepository.findTopSimilarChunks(
                    repo.getId(),
                    testUser.getId() + 99999L,
                    basisVector(dims, 0),
                    5
            ).isEmpty());

            // Verify ON DELETE CASCADE removes code_chunks when indexed_files row is deleted
            indexedFileRepository.delete(file);
            indexedFileRepository.flush();
            assertTrue(codeChunkJdbcRepository.findByIndexedFileId(file.getId()).isEmpty());
        } finally {
            if (file != null && file.getId() != null) {
                codeChunkJdbcRepository.deleteByIndexedFileId(file.getId());
                indexedFileRepository.findById(file.getId()).ifPresent(indexedFileRepository::delete);
            }
            if (repo != null && repo.getId() != null) {
                connectedRepositoryRepository.findById(repo.getId()).ifPresent(connectedRepositoryRepository::delete);
            }
            if (testUser != null && testUser.getId() != null) {
                userRepository.findById(testUser.getId()).ifPresent(userRepository::delete);
            }
        }
    }

    private float[] basisVector(int dims, int activeIndex) {
        float[] vector = new float[dims];
        vector[activeIndex] = 1.0f;
        return vector;
    }
}
