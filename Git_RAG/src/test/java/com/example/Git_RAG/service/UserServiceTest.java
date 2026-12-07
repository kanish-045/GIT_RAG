package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.UserProfileResponse;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
class UserServiceTest {

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @BeforeEach
    void setUp() {
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void upsertCreatesAndUpdatesUserWithEncryptedToken() {
        User created = userService.upsertGitHubUser(
                12345L,
                "octocat",
                "The Octocat",
                "octocat@example.com",
                "https://avatars.githubusercontent.com/u/12345",
                "gho_initial_token"
        );

        assertNotNull(created.getId());
        assertEquals(12345L, created.getGithubId());
        assertNotEquals("gho_initial_token", created.getEncryptedAccessToken());
        assertEquals("gho_initial_token", userService.getDecryptedAccessToken(created.getId()));

        User updated = userService.upsertGitHubUser(
                12345L,
                "octocat-updated",
                "Octocat Updated",
                "new@example.com",
                "https://avatars.githubusercontent.com/u/12345?v=2",
                "gho_rotated_token"
        );

        assertEquals(created.getId(), updated.getId());
        assertEquals(1L, userRepository.count());
        assertEquals("gho_rotated_token", userService.getDecryptedAccessToken(updated.getId()));

        UserProfileResponse profile = userService.getProfileById(updated.getId());
        assertEquals("octocat-updated", profile.username());
        assertEquals("new@example.com", profile.email());
    }
}
