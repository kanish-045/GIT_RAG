package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.UserProfileResponse;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.UserRepository;
import com.example.Git_RAG.security.TokenEncryptionService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages persisted user profiles and encrypted GitHub OAuth credentials.
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    private final TokenEncryptionService tokenEncryptionService;

    public UserService(UserRepository userRepository, TokenEncryptionService tokenEncryptionService) {
        this.userRepository = userRepository;
        this.tokenEncryptionService = tokenEncryptionService;
    }

    /**
     * Creates or updates a user record from GitHub OAuth2 profile attributes.
     */
    @Transactional
    public User upsertGitHubUser(
            Long githubId,
            String username,
            String name,
            String email,
            String avatarUrl,
            String rawAccessToken
    ) {
        String encryptedToken = tokenEncryptionService.encrypt(rawAccessToken);

        User user = userRepository.findByGithubId(githubId)
                .orElseGet(() -> User.builder()
                        .githubId(githubId)
                        .build());

        user.setUsername(username);
        user.setName(name);
        if (email != null && !email.isBlank()) {
            user.setEmail(email);
        }
        user.setAvatarUrl(avatarUrl);
        user.setEncryptedAccessToken(encryptedToken);

        return userRepository.save(user);
    }

    /**
     * Returns the safe profile DTO for the currently authenticated application user.
     */
    @Transactional(readOnly = true)
    public UserProfileResponse getProfileById(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Authenticated user record not found."));
        return toProfileResponse(user);
    }

    /**
     * Retrieves and decrypts the GitHub access token strictly for backend-to-GitHub API calls.
     */
    @Transactional(readOnly = true)
    public String getDecryptedAccessToken(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Authenticated user record not found."));

        if (user.getEncryptedAccessToken() == null || user.getEncryptedAccessToken().isBlank()) {
            throw new GitHubApiException(
                    HttpStatus.UNAUTHORIZED,
                    "GitHub access token is unavailable. Please sign in again."
            );
        }
        return tokenEncryptionService.decrypt(user.getEncryptedAccessToken());
    }

    private UserProfileResponse toProfileResponse(User user) {
        return new UserProfileResponse(
                user.getId(),
                user.getGithubId(),
                user.getUsername(),
                user.getName(),
                user.getEmail(),
                user.getAvatarUrl(),
                user.getCreatedAt(),
                user.getUpdatedAt()
        );
    }
}
