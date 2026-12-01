package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.exception.GitHubApiException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Integrates with the GitHub REST API on behalf of the currently authenticated user.
 */
@Service
public class GitHubService {

    private static final int MIN_PAGE = 1;
    private static final int MIN_PER_PAGE = 1;
    private static final int MAX_PER_PAGE = 100;

    private static final ParameterizedTypeReference<List<GitHubRepoPayload>> REPO_LIST_TYPE =
            new ParameterizedTypeReference<>() {};
    private static final Pattern LINK_PATTERN =
            Pattern.compile("<[^>]*[?&]page=(\\d+)[^>]*>;\\s*rel=\"(next|prev|last|first)\"");

    private final UserService userService;
    private final RestClient restClient;

    public GitHubService(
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

    /**
     * Fetches a paginated list of repositories accessible to the authenticated user.
     */
    public PagedRepositoriesResponse getAuthenticatedUserRepositories(Long userId, int page, int perPage) {
        if (page < MIN_PAGE) {
            throw new IllegalArgumentException("Page number must be at least 1.");
        }
        if (perPage < MIN_PER_PAGE || perPage > MAX_PER_PAGE) {
            throw new IllegalArgumentException("perPage must be between 1 and 100.");
        }

        String accessToken = userService.getDecryptedAccessToken(userId);

        try {
            ResponseEntity<List<GitHubRepoPayload>> response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/user/repos")
                            .queryParam("page", page)
                            .queryParam("per_page", perPage)
                            .queryParam("sort", "updated")
                            .queryParam("direction", "desc")
                            .build())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .toEntity(REPO_LIST_TYPE);

            List<GitHubRepoPayload> payloads = response.getBody() != null
                    ? response.getBody()
                    : Collections.emptyList();

            List<GitHubRepositoryResponse> repositories = payloads.stream()
                    .map(this::toRepositoryResponse)
                    .toList();

            PaginationLinks links = parseLinkHeader(response.getHeaders().getFirst(HttpHeaders.LINK));

            return new PagedRepositoriesResponse(
                    repositories,
                    page,
                    perPage,
                    links.nextPage() != null,
                    links.previousPage() != null || page > 1,
                    links.nextPage(),
                    links.previousPage() != null ? links.previousPage() : (page > 1 ? page - 1 : null),
                    links.lastPage()
            );
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.UNAUTHORIZED.value()) {
                throw new GitHubApiException(
                        HttpStatus.UNAUTHORIZED,
                        "GitHub token is expired or revoked. Please sign in with GitHub again.",
                        ex
                );
            }
            if (ex.getStatusCode().value() == HttpStatus.FORBIDDEN.value()) {
                throw new GitHubApiException(
                        HttpStatus.FORBIDDEN,
                        "GitHub API access forbidden or rate limit exceeded.",
                        ex
                );
            }
            throw new GitHubApiException(
                    HttpStatus.BAD_GATEWAY,
                    "Failed to retrieve repositories from GitHub (status " + ex.getStatusCode().value() + ").",
                    ex
            );
        } catch (RestClientException ex) {
            throw new GitHubApiException(
                    HttpStatus.BAD_GATEWAY,
                    "Unable to reach GitHub API.",
                    ex
            );
        }
    }

    private GitHubRepositoryResponse toRepositoryResponse(GitHubRepoPayload payload) {
        return new GitHubRepositoryResponse(
                payload.id(),
                payload.name(),
                payload.fullName(),
                payload.description(),
                payload.isPrivate(),
                payload.defaultBranch(),
                payload.htmlUrl(),
                payload.updatedAt()
        );
    }

    private PaginationLinks parseLinkHeader(String linkHeader) {
        if (linkHeader == null || linkHeader.isBlank()) {
            return new PaginationLinks(null, null, null);
        }

        Integer next = null;
        Integer prev = null;
        Integer last = null;

        Matcher matcher = LINK_PATTERN.matcher(linkHeader);
        while (matcher.find()) {
            int parsedPage = Integer.parseInt(matcher.group(1));
            String rel = matcher.group(2);
            switch (rel) {
                case "next" -> next = parsedPage;
                case "prev" -> prev = parsedPage;
                case "last" -> last = parsedPage;
                default -> {
                    // Ignore "first" link
                }
            }
        }
        return new PaginationLinks(next, prev, last);
    }

    private record PaginationLinks(Integer nextPage, Integer previousPage, Integer lastPage) {
    }

    private record GitHubRepoPayload(
            @JsonProperty("id") Long id,
            @JsonProperty("name") String name,
            @JsonProperty("full_name") String fullName,
            @JsonProperty("description") String description,
            @JsonProperty("private") boolean isPrivate,
            @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("updated_at") Instant updatedAt
    ) {
    }
}
