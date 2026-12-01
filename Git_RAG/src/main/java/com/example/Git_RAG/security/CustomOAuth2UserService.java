package com.example.Git_RAG.security;

import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.service.UserService;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;

/**
 * Loads the authenticated GitHub user profile, resolves primary email if private,
 * persists/updates the local user with an encrypted token, and returns {@link GitHubUserPrincipal}.
 */
@Service
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    private static final Logger log = LoggerFactory.getLogger(CustomOAuth2UserService.class);
    private static final ParameterizedTypeReference<List<GitHubEmailPayload>> EMAIL_LIST_TYPE =
            new ParameterizedTypeReference<>() {};

    private final UserService userService;
    private final RestClient restClient;

    public CustomOAuth2UserService(
            UserService userService,
            @Value("${app.github.api-base-url:https://api.github.com}") String githubApiBaseUrl
    ) {
        this.userService = userService;
        this.restClient = RestClient.builder()
                .baseUrl(githubApiBaseUrl)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oAuth2User = super.loadUser(userRequest);

        Object idAttr = oAuth2User.getAttribute("id");
        String username = oAuth2User.getAttribute("login");
        if (!(idAttr instanceof Number idNumber) || username == null || username.isBlank()) {
            throw new OAuth2AuthenticationException(
                    new OAuth2Error("invalid_user_info", "GitHub profile response is missing id or login.", null)
            );
        }

        Long githubId = idNumber.longValue();
        String name = oAuth2User.getAttribute("name");
        String email = oAuth2User.getAttribute("email");
        String avatarUrl = oAuth2User.getAttribute("avatar_url");
        String accessToken = userRequest.getAccessToken().getTokenValue();

        if (email == null || email.isBlank()) {
            email = fetchPrimaryEmail(accessToken);
        }

        User savedUser = userService.upsertGitHubUser(
                githubId,
                username,
                name,
                email,
                avatarUrl,
                accessToken
        );

        return new GitHubUserPrincipal(
                savedUser.getId(),
                savedUser.getGithubId(),
                savedUser.getUsername(),
                oAuth2User.getAttributes(),
                oAuth2User.getAuthorities()
        );
    }

    private String fetchPrimaryEmail(String accessToken) {
        try {
            List<GitHubEmailPayload> emails = restClient.get()
                    .uri("/user/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(EMAIL_LIST_TYPE);

            if (emails == null || emails.isEmpty()) {
                return null;
            }

            return emails.stream()
                    .filter(e -> e.primary() && e.verified() && e.email() != null)
                    .map(GitHubEmailPayload::email)
                    .findFirst()
                    .or(() -> emails.stream()
                            .filter(e -> e.primary() && e.email() != null)
                            .map(GitHubEmailPayload::email)
                            .findFirst())
                    .or(() -> emails.stream()
                            .filter(e -> e.verified() && e.email() != null)
                            .map(GitHubEmailPayload::email)
                            .findFirst())
                    .orElse(null);
        } catch (RestClientException ex) {
            log.warn("Could not fetch GitHub user primary email from /user/emails: {}", ex.getMessage());
            return null;
        }
    }

    private record GitHubEmailPayload(
            @JsonProperty("email") String email,
            @JsonProperty("primary") boolean primary,
            @JsonProperty("verified") boolean verified
    ) {
    }
}
