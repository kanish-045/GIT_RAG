package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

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
                        "updated_at": "2026-01-15T10:30:00Z"
                      }
                    ]
                    """;
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Link",
                    "<https://api.github.com/user/repos?page=2&per_page=10>; rel=\"next\", " +
                            "<https://api.github.com/user/repos?page=4&per_page=10>; rel=\"last\"");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockGitHubServer.start();

        UserService stubUserService = new StubUserService("gho_test_token");
        GitHubService gitHubService = new GitHubService(stubUserService, baseUrl);

        PagedRepositoriesResponse response = gitHubService.getAuthenticatedUserRepositories(1L, 1, 10);

        assertEquals(1, response.repositories().size());
        assertEquals(101L, response.repositories().getFirst().id());
        assertEquals("octocat/git-rag", response.repositories().getFirst().fullName());
        assertFalse(response.repositories().getFirst().isPrivate());
        assertTrue(response.hasNext());
        assertFalse(response.hasPrevious());
        assertEquals(2, response.nextPage());
        assertEquals(4, response.lastPage());
    }

    @Test
    void throwsUnauthorizedWhenGitHubRejectsToken() {
        mockGitHubServer.createContext("/user/repos", exchange -> {
            byte[] bytes = "{\"message\":\"Bad credentials\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        mockGitHubServer.start();

        UserService stubUserService = new StubUserService("gho_revoked");
        GitHubService gitHubService = new GitHubService(stubUserService, baseUrl);

        GitHubApiException ex = assertThrows(
                GitHubApiException.class,
                () -> gitHubService.getAuthenticatedUserRepositories(1L, 1, 30)
        );
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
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
