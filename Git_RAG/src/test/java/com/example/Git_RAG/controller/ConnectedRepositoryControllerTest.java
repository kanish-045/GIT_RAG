package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.ConnectedRepositoryResponse;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.exception.DuplicateResourceException;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.ConnectedRepositoryService;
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

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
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
class ConnectedRepositoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ConnectedRepositoryService connectedRepositoryService;

    private GitHubUserPrincipal createPrincipal(Long userId, Long githubId, String username) {
        return new GitHubUserPrincipal(
                userId,
                githubId,
                username,
                Map.of("id", githubId, "login", username),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );
    }

    @Test
    void unauthenticatedAccessReturns401() throws Exception {
        mockMvc.perform(get("/api/connected-repositories"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void connectAndListRepositoriesForAuthenticatedUser() throws Exception {
        GitHubUserPrincipal alice = createPrincipal(1L, 1001L, "alice");
        ConnectedRepositoryResponse responseItem = new ConnectedRepositoryResponse(
                10L,
                501L,
                "git-rag",
                "alice/git-rag",
                "AI repo assistant",
                "https://github.com/alice/git-rag",
                "main",
                RepositoryVisibility.PUBLIC,
                "Java",
                Instant.parse("2026-02-01T10:00:00Z"),
                IndexingStatus.NOT_INDEXED,
                null,
                null,
                null,
                0L,
                Instant.parse("2026-02-02T10:00:00Z"),
                Instant.parse("2026-02-02T10:00:00Z")
        );

        when(connectedRepositoryService.connectRepositories(1L, 1001L, List.of(501L)))
                .thenReturn(List.of(responseItem));
        when(connectedRepositoryService.getConnectedRepositories(1L))
                .thenReturn(List.of(responseItem));

        mockMvc.perform(post("/api/connected-repositories")
                        .with(oauth2Login().oauth2User(alice))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"githubRepoIds\":[501]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].id").value(10))
                .andExpect(jsonPath("$[0].githubRepoId").value(501))
                .andExpect(jsonPath("$[0].indexingStatus").value("NOT_INDEXED"));

        mockMvc.perform(get("/api/connected-repositories").with(oauth2Login().oauth2User(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fullName").value("alice/git-rag"));
    }

    @Test
    void duplicateAndForbiddenErrorsReturnProperHttpCodes() throws Exception {
        GitHubUserPrincipal alice = createPrincipal(1L, 1001L, "alice");
        GitHubUserPrincipal bob = createPrincipal(2L, 2002L, "bob");

        when(connectedRepositoryService.connectRepositories(1L, 1001L, List.of(501L)))
                .thenThrow(new DuplicateResourceException("GitHub repository 501 is already connected."));

        mockMvc.perform(post("/api/connected-repositories")
                        .with(oauth2Login().oauth2User(alice))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"githubRepoIds\":[501]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        when(connectedRepositoryService.getConnectedRepository(2L, 10L))
                .thenThrow(new ForbiddenException("You do not have permission to access this connected repository."));

        mockMvc.perform(get("/api/connected-repositories/10").with(oauth2Login().oauth2User(bob)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        doThrow(new ForbiddenException("You do not have permission to access this connected repository."))
                .when(connectedRepositoryService).disconnectRepository(2L, 10L);

        mockMvc.perform(delete("/api/connected-repositories/10")
                        .with(oauth2Login().oauth2User(bob))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        doNothing().when(connectedRepositoryService).disconnectRepository(1L, 10L);

        mockMvc.perform(delete("/api/connected-repositories/10")
                        .with(oauth2Login().oauth2User(alice))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Repository removed from workspace."));
    }
}
