package com.example.Git_RAG.security;

import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import com.example.Git_RAG.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityIntegrationTest {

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

    private User savedUser;

    @BeforeEach
    void setUp() {
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();
        savedUser = userService.upsertGitHubUser(
                998877L,
                "testuser",
                "Test User",
                "test@example.com",
                "https://avatars.githubusercontent.com/u/998877",
                "gho_secret_token"
        );
    }

    @Test
    void unauthenticatedRequestsToProtectedEndpointsReturn401Json() throws Exception {
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"));

        mockMvc.perform(get("/api/github/repositories"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void authGitHubInitiatesOAuth2AuthorizationFlow() throws Exception {
        mockMvc.perform(get("/api/auth/github"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/oauth2/authorization/github"));

        mockMvc.perform(get("/oauth2/authorization/github"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", containsString("https://github.com/login/oauth/authorize")));
    }

    @Test
    void authenticatedUserCanFetchProfileWithoutExposingToken() throws Exception {
        GitHubUserPrincipal principal = new GitHubUserPrincipal(
                savedUser.getId(),
                savedUser.getGithubId(),
                savedUser.getUsername(),
                Map.of("id", savedUser.getGithubId(), "login", savedUser.getUsername()),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        mockMvc.perform(get("/api/auth/me").with(oauth2Login().oauth2User(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(savedUser.getId()))
                .andExpect(jsonPath("$.githubId").value(998877L))
                .andExpect(jsonPath("$.username").value("testuser"))
                .andExpect(jsonPath("$.email").value("test@example.com"))
                .andExpect(jsonPath("$.encryptedAccessToken").doesNotExist())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
    }

    @Test
    void logoutRequiresCsrfAndReturns200JsonWithValidCsrf() throws Exception {
        GitHubUserPrincipal principal = new GitHubUserPrincipal(
                savedUser.getId(),
                savedUser.getGithubId(),
                savedUser.getUsername(),
                Map.of("id", savedUser.getGithubId(), "login", savedUser.getUsername()),
                AuthorityUtils.createAuthorityList("ROLE_USER")
        );

        mockMvc.perform(post("/api/auth/logout").with(oauth2Login().oauth2User(principal)))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/auth/logout").with(oauth2Login().oauth2User(principal)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Logged out successfully."));
    }
}
