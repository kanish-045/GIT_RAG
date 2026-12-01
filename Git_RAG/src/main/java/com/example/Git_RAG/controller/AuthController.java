package com.example.Git_RAG.controller;

import com.example.Git_RAG.dto.UserProfileResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.security.GitHubUserPrincipal;
import com.example.Git_RAG.service.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.view.RedirectView;

/**
 * Authentication endpoints for GitHub OAuth 2.0 login and current user profile retrieval.
 * Logout is handled at POST /api/auth/logout via Spring Security's LogoutFilter.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;

    public AuthController(UserService userService) {
        this.userService = userService;
    }

    /**
     * Initiates GitHub OAuth 2.0 login by forwarding to Spring Security's authorization endpoint.
     */
    @GetMapping("/github")
    public RedirectView initiateGitHubLogin() {
        return new RedirectView("/oauth2/authorization/github", true);
    }

    /**
     * Returns the currently authenticated user's profile from the application database.
     */
    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> getCurrentUser(
            @AuthenticationPrincipal GitHubUserPrincipal principal
    ) {
        if (principal == null) {
            throw new GitHubApiException(HttpStatus.UNAUTHORIZED, "User is not authenticated.");
        }
        return ResponseEntity.ok(userService.getProfileById(principal.getUserId()));
    }
}
