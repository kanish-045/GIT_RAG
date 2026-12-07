package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.exception.GitHubApiException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitHubServiceTest {

    private HttpServer mockGitHubServer;
    private String baseUrl;

    @BeforeEach
    void setUp() throws IOException {
        mockGitHubServer = HttpServer.create(new InetSocketAddress(0), 0);
        baseUrl = "http://localhost:" + mockGitHubServer.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        mockGitHubServer.stop(0);
    }

    @Test
    void fetchesRepositoriesAndParsesPaginationLinks() {
        mockGitHubServer.createContext("/user/repos", exchange -> {
            assertEquals("Bearer gho_test_token", exchange.getRequestHeaders().getFirst("Authorization"));
            assertTrue(exchange.getRequestURI().getQuery().contains("page=1"));
            assertTrue(exchange.getRequestURI().getQuery().contains("per_page=10"));

            String body = """
                    [
                      {
                        "id": 101,
                        "name": "git-rag",
                        "full_name": "octocat/git-rag",
                        "description": "AI GitHub Assistant",
                        "private": false,
                        "default_branch": "main",
                        "html_url": "https://github.com/octocat/git-rag",
                        "language": "Java",
                        "updated_at": "2026-01-15T10:30:00Z"
                      }
                    ]
                    """;
            exchange.getResponseHeaders().add("Link",
                    "<https://api.github.com/user/repos?page=2&per_page=10>; rel=\"next\", " +
                            "<https://api.github.com/user/repos?page=4&per_page=10>; rel=\"last\"");
            sendJson(exchange, 200, body);
        });
        mockGitHubServer.start();

        GitHubService gitHubService = new GitHubService(new StubUserService("gho_test_token"), baseUrl);

        PagedRepositoriesResponse response = gitHubService.getAuthenticatedUserRepositories(1L, 1, 10);

        assertEquals(1, response.repositories().size());
        assertEquals(101L, response.repositories().getFirst().id());
        assertEquals("octocat/git-rag", response.repositories().getFirst().fullName());
        assertEquals("Java", response.repositories().getFirst().language());
        assertFalse(response.repositories().getFirst().isPrivate());
        assertTrue(response.hasNext());
        assertFalse(response.hasPrevious());
        assertEquals(2, response.nextPage());
        assertEquals(4, response.lastPage());
    }

    @Test
    void throwsUnauthorizedWhenGitHubRejectsToken() {
        mockGitHubServer.createContext("/user/repos", exchange ->
                sendJson(exchange, 401, "{\"message\":\"Bad credentials\"}"));
        mockGitHubServer.start();

        GitHubService gitHubService = new GitHubService(new StubUserService("gho_revoked"), baseUrl);

        GitHubApiException ex = assertThrows(
                GitHubApiException.class,
                () -> gitHubService.getAuthenticatedUserRepositories(1L, 1, 30)
        );
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
    }

    @Test
    void verifiesRepositoryOwnershipByAuthenticatedGitHubAccount() {
        mockGitHubServer.createContext("/repositories/101", exchange ->
                sendJson(exchange, 200, """
                        {
                          "id": 101,
                          "name": "git-rag",
                          "full_name": "octocat/git-rag",
                          "description": "Owned repo",
                          "private": false,
                          "default_branch": "main",
                          "html_url": "https://github.com/octocat/git-rag",
                          "language": "Java",
                          "updated_at": "2026-01-15T10:30:00Z",
                          "owner": { "id": 555 }
                        }
                        """));
        mockGitHubServer.createContext("/repositories/999", exchange ->
                sendJson(exchange, 200, """
                        {
                          "id": 999,
                          "name": "someone-elses-repo",
                          "full_name": "other/repo",
                          "private": false,
                          "default_branch": "main",
                          "html_url": "https://github.com/other/repo",
                          "owner": { "id": 777 }
                        }
                        """));
        mockGitHubServer.start();

        GitHubService gitHubService = new GitHubService(new StubUserService("gho_test_token"), baseUrl);

        GitHubRepositoryResponse verified = gitHubService.getVerifiedRepositoryById(1L, 555L, 101L);
        assertEquals("octocat/git-rag", verified.fullName());
        assertEquals("Java", verified.language());

        assertThrows(
                ForbiddenException.class,
                () -> gitHubService.getVerifiedRepositoryById(1L, 555L, 999L)
        );
    }

    @Test
    void fetchesTreeNormallyAndFallsBackWhenRecursiveTreeIsTruncated() {
        AtomicBoolean visitedNodeModulesTree = new AtomicBoolean(false);

        mockGitHubServer.createContext("/repos/octocat/big-repo/branches/main", exchange ->
                sendJson(exchange, 200, """
                        {
                          "commit": {
                            "sha": "commit-sha-123",
                            "commit": { "tree": { "sha": "root-tree-sha" } }
                          }
                        }
                        """));

        mockGitHubServer.createContext("/repos/octocat/big-repo/git/trees/commit-sha-123", exchange ->
                sendJson(exchange, 200, """
                        {
                          "sha": "root-tree-sha",
                          "truncated": true,
                          "tree": [
                            { "path": "README.md", "type": "blob", "sha": "blob-readme", "size": 25 }
                          ]
                        }
                        """));

        mockGitHubServer.createContext("/repos/octocat/big-repo/git/trees/root-tree-sha", exchange ->
                sendJson(exchange, 200, """
                        {
                          "sha": "root-tree-sha",
                          "truncated": false,
                          "tree": [
                            { "path": "README.md", "type": "blob", "sha": "blob-readme", "size": 25 },
                            { "path": "src", "type": "tree", "sha": "src-tree-sha" },
                            { "path": "node_modules", "type": "tree", "sha": "nm-tree-sha" }
                          ]
                        }
                        """));

        mockGitHubServer.createContext("/repos/octocat/big-repo/git/trees/src-tree-sha", exchange ->
                sendJson(exchange, 200, """
                        {
                          "sha": "src-tree-sha",
                          "truncated": false,
                          "tree": [
                            { "path": "App.java", "type": "blob", "sha": "blob-app", "size": 120 }
                          ]
                        }
                        """));

        mockGitHubServer.createContext("/repos/octocat/big-repo/git/trees/nm-tree-sha", exchange -> {
            visitedNodeModulesTree.set(true);
            sendJson(exchange, 200, "{\"sha\":\"nm-tree-sha\",\"truncated\":false,\"tree\":[]}");
        });

        mockGitHubServer.start();

        GitHubService gitHubService = new GitHubService(new StubUserService("gho_test_token"), baseUrl);
        GitHubService.RepositoryTreeSnapshot snapshot =
                gitHubService.fetchRepositoryTree(1L, "octocat/big-repo", "main");

        assertTrue(snapshot.truncatedFallbackUsed());
        assertEquals("commit-sha-123", snapshot.commitSha());
        assertEquals(2, snapshot.blobs().size());
        assertTrue(snapshot.blobs().stream().anyMatch(b -> b.path().equals("README.md")));
        assertTrue(snapshot.blobs().stream().anyMatch(b -> b.path().equals("src/App.java")));
        assertFalse(visitedNodeModulesTree.get());
    }

    @Test
    void translatesRateLimitAndDecodesMultilineBase64WhileRejectingBinary() {
        String sourceText = "public class App {\n    // hello\n}\n";
        String base64WithNewlines = Base64.getMimeEncoder(16, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(sourceText.getBytes(StandardCharsets.UTF_8));
        String binaryBase64 = Base64.getEncoder().encodeToString(new byte[]{0x41, 0x00, 0x42});

        mockGitHubServer.createContext("/repos/octocat/repo/git/blobs/text-sha", exchange ->
                sendJson(exchange, 200, """
                        {
                          "sha": "text-sha",
                          "size": %d,
                          "encoding": "base64",
                          "content": "%s"
                        }
                        """.formatted(sourceText.length(), base64WithNewlines.replace("\n", "\\n"))));

        mockGitHubServer.createContext("/repos/octocat/repo/git/blobs/bin-sha", exchange ->
                sendJson(exchange, 200, """
                        {
                          "sha": "bin-sha",
                          "size": 3,
                          "encoding": "base64",
                          "content": "%s"
                        }
                        """.formatted(binaryBase64)));

        mockGitHubServer.createContext("/repos/octocat/repo/branches/main", exchange -> {
            exchange.getResponseHeaders().add("X-RateLimit-Remaining", "0");
            sendJson(exchange, 403, "{\"message\":\"API rate limit exceeded\"}");
        });

        mockGitHubServer.start();

        GitHubService gitHubService = new GitHubService(new StubUserService("gho_test_token"), baseUrl);

        Optional<String> decoded = gitHubService.fetchTextBlobContent(1L, "octocat/repo", "text-sha");
        assertTrue(decoded.isPresent());
        assertEquals(sourceText, decoded.get());

        Optional<String> binary = gitHubService.fetchTextBlobContent(1L, "octocat/repo", "bin-sha");
        assertTrue(binary.isEmpty());

        GitHubApiException rateLimitEx = assertThrows(
                GitHubApiException.class,
                () -> gitHubService.fetchRepositoryTree(1L, "octocat/repo", "main")
        );
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateLimitEx.getStatus());
    }

    private void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final class StubUserService extends UserService {
        private final String token;

        private StubUserService(String token) {
            super(null, null);
            this.token = token;
        }

        @Override
        public String getDecryptedAccessToken(Long userId) {
            return token;
        }
    }
}
