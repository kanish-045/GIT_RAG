package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.GitHubService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GitHubControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GitHubService gitHubService;

    @Test
    void authenticatedUserReceivesPaginatedRepositoriesScopedToTheirPrincipal() throws Exception {
        GitHubUserPrincipal principal = new GitHubUserPrincipal(
                42L,
                998877L,
                "octocat",
                Map.of("id", 998877L, "login", "octocat"),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        PagedRepositoriesResponse stubResponse = new PagedRepositoriesResponse(
                List.of(new GitHubRepositoryResponse(
                        101L,
                        "git-rag",
                        "octocat/git-rag",
                        "AI Repo Assistant",
                        false,
                        "main",
                        "https://github.com/octocat/git-rag",
                        "Java",
                        Instant.parse("2026-01-15T10:30:00Z")
                )),
                1,
                20,
                true,
                false,
                2,
                null,
                3
        );

        when(gitHubService.getAuthenticatedUserRepositories(42L, 1, 20)).thenReturn(stubResponse);

        mockMvc.perform(get("/api/github/repositories")
                        .param("page", "1")
                        .param("per_page", "20")
                        .with(oauth2Login().oauth2User(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].id").value(101))
                .andExpect(jsonPath("$.repositories[0].fullName").value("octocat/git-rag"))
                .andExpect(jsonPath("$.repositories[0].isPrivate").value(false))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.nextPage").value(2));

        verify(gitHubService).getAuthenticatedUserRepositories(42L, 1, 20);
    }

    @Test
    void invalidPaginationReturns400Json() throws Exception {
        GitHubUserPrincipal principal = new GitHubUserPrincipal(
                42L,
                998877L,
                "octocat",
                Map.of("id", 998877L, "login", "octocat"),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        when(gitHubService.getAuthenticatedUserRepositories(42L, 0, 30))
                .thenThrow(new IllegalArgumentException("Page number must be at least 1."));

        mockMvc.perform(get("/api/github/repositories")
                        .param("page", "0")
                        .with(oauth2Login().oauth2User(principal)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Page number must be at least 1."));
    }
}
