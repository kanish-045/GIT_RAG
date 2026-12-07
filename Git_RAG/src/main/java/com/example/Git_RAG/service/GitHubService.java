package com.example.Git_RAG.service;

import com.example.Git_RAG.config.IndexingProperties;
import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.dto.PagedRepositoriesResponse;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.exception.GitHubApiException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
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
    private final IndexingProperties indexingProperties;
    private final RepositoryFileFilter fileFilter;
    private final RestClient restClient;

    @Autowired
    public GitHubService(
            UserService userService,
            IndexingProperties indexingProperties,
            RepositoryFileFilter fileFilter,
            @Value("${app.github.api-base-url:https://api.github.com}") String githubApiBaseUrl
    ) {
        this.userService = userService;
        this.indexingProperties = indexingProperties;
        this.fileFilter = fileFilter;
        this.restClient = RestClient.builder()
                .baseUrl(githubApiBaseUrl)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .build();
    }

    /**
     * Convenience constructor for tests using default indexing properties.
     */
    public GitHubService(UserService userService, String githubApiBaseUrl) {
        this(
                userService,
                new IndexingProperties(),
                new RepositoryFileFilter(new IndexingProperties()),
                githubApiBaseUrl
        );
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
            throw translateGitHubResponseException(ex, "Failed to retrieve repositories from GitHub");
        } catch (RestClientException ex) {
            throw new GitHubApiException(HttpStatus.BAD_GATEWAY, "Unable to reach GitHub API.", ex);
        }
    }

    /**
     * Fetches authoritative repository metadata from GitHub and verifies ownership or collaborator access
     * for the currently authenticated GitHub account.
     */
    public GitHubRepositoryResponse getVerifiedRepositoryById(
            Long userId,
            Long authenticatedGithubId,
            Long githubRepoId
    ) {
        String accessToken = userService.getDecryptedAccessToken(userId);

        try {
            GitHubRepoPayload payload = restClient.get()
                    .uri("/repositories/{id}", githubRepoId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(GitHubRepoPayload.class);

            if (payload == null || payload.id() == null) {
                throw new ResourceNotFoundException("GitHub repository " + githubRepoId + " was not found.");
            }

            if (!hasVerifiedRepositoryAccess(payload, authenticatedGithubId)) {
                throw new ForbiddenException(
                        "Authenticated GitHub account does not have ownership or collaborator access to repository "
                                + payload.fullName() + "."
                );
            }

            return toRepositoryResponse(payload);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                throw new ResourceNotFoundException(
                        "GitHub repository " + githubRepoId + " was not found or is not accessible."
                );
            }
            throw translateGitHubResponseException(ex, "Failed to verify repository " + githubRepoId + " on GitHub");
        } catch (RestClientException ex) {
            throw new GitHubApiException(HttpStatus.BAD_GATEWAY, "Unable to reach GitHub API.", ex);
        }
    }

    /**
     * Extracts the complete repository blob tree for a branch, automatically falling back to
     * pruned directory-by-directory traversal when GitHub marks a recursive tree response as truncated.
     */
    public RepositoryTreeSnapshot fetchRepositoryTree(Long userId, String fullName, String branch) {
        RepoCoordinates coords = parseFullName(fullName);
        String accessToken = userService.getDecryptedAccessToken(userId);

        BranchHead branchHead = fetchBranchHead(accessToken, coords, branch);
        GitTreePayload recursiveTree = fetchTree(accessToken, coords, branchHead.commitSha(), true);

        if (recursiveTree == null || recursiveTree.tree() == null) {
            return new RepositoryTreeSnapshot(branchHead.commitSha(), List.of(), false);
        }

        if (!recursiveTree.truncated()) {
            List<GitTreeBlob> blobs = recursiveTree.tree().stream()
                    .filter(entry -> "blob".equals(entry.type()) && entry.path() != null && entry.sha() != null)
                    .map(entry -> new GitTreeBlob(entry.path(), entry.sha(), entry.size() != null ? entry.size() : 0L))
                    .toList();
            return new RepositoryTreeSnapshot(branchHead.commitSha(), blobs, false);
        }

        String rootTreeSha = branchHead.treeSha() != null ? branchHead.treeSha() : recursiveTree.sha();
        List<GitTreeBlob> traversedBlobs = traverseNonRecursiveTree(accessToken, coords, rootTreeSha);
        return new RepositoryTreeSnapshot(branchHead.commitSha(), traversedBlobs, true);
    }

    /**
     * Retrieves and decodes a UTF-8 text blob via GitHub's Git Blob API (supports files > 1 MB).
     * Returns empty if the decoded payload is binary (contains NUL bytes or invalid UTF-8).
     */
    public Optional<String> fetchTextBlobContent(Long userId, String fullName, String blobSha) {
        RepoCoordinates coords = parseFullName(fullName);
        String accessToken = userService.getDecryptedAccessToken(userId);

        try {
            GitBlobPayload payload = restClient.get()
                    .uri("/repos/{owner}/{repo}/git/blobs/{sha}", coords.owner(), coords.repo(), blobSha)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(GitBlobPayload.class);

            if (payload == null || payload.content() == null) {
                return Optional.empty();
            }

            byte[] rawBytes;
            if ("base64".equalsIgnoreCase(payload.encoding())) {
                rawBytes = Base64.getMimeDecoder().decode(payload.content());
            } else {
                rawBytes = payload.content().getBytes(StandardCharsets.UTF_8);
            }

            return decodeUtf8Text(rawBytes);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                throw new ResourceNotFoundException("GitHub blob " + blobSha + " was not found.");
            }
            throw translateGitHubResponseException(ex, "Failed to fetch blob " + blobSha + " from GitHub");
        } catch (RestClientException ex) {
            throw new GitHubApiException(HttpStatus.BAD_GATEWAY, "Unable to reach GitHub API.", ex);
        }
    }

    private BranchHead fetchBranchHead(String accessToken, RepoCoordinates coords, String branch) {
        try {
            GitBranchPayload payload = restClient.get()
                    .uri("/repos/{owner}/{repo}/branches/{branch}", coords.owner(), coords.repo(), branch)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(GitBranchPayload.class);

            if (payload == null || payload.commit() == null || payload.commit().sha() == null) {
                throw new GitHubApiException(
                        HttpStatus.BAD_GATEWAY,
                        "GitHub did not return a valid commit SHA for branch '" + branch + "'."
                );
            }

            String treeSha = payload.commit().commit() != null && payload.commit().commit().tree() != null
                    ? payload.commit().commit().tree().sha()
                    : null;
            return new BranchHead(payload.commit().sha(), treeSha);
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            if (code == HttpStatus.NOT_FOUND.value()) {
                throw new ResourceNotFoundException(
                        "Repository '" + coords.owner() + "/" + coords.repo()
                                + "' or branch '" + branch + "' was not found on GitHub."
                );
            }
            if (code == HttpStatus.CONFLICT.value()) {
                throw new GitHubApiException(
                        HttpStatus.CONFLICT,
                        "Repository '" + coords.owner() + "/" + coords.repo() + "' is empty and has no commits.",
                        ex
                );
            }
            throw translateGitHubResponseException(ex, "Failed to resolve branch '" + branch + "' on GitHub");
        } catch (RestClientException ex) {
            throw new GitHubApiException(HttpStatus.BAD_GATEWAY, "Unable to reach GitHub API.", ex);
        }
    }

    private GitTreePayload fetchTree(String accessToken, RepoCoordinates coords, String sha, boolean recursive) {
        try {
            return restClient.get()
                    .uri(uriBuilder -> {
                        var builder = uriBuilder.path("/repos/{owner}/{repo}/git/trees/{sha}");
                        if (recursive) {
                            builder.queryParam("recursive", 1);
                        }
                        return builder.build(coords.owner(), coords.repo(), sha);
                    })
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(GitTreePayload.class);
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            if (code == HttpStatus.NOT_FOUND.value()) {
                throw new ResourceNotFoundException(
                        "Git tree '" + sha + "' for '" + coords.owner() + "/" + coords.repo() + "' was not found."
                );
            }
            if (code == HttpStatus.CONFLICT.value()) {
                throw new GitHubApiException(
                        HttpStatus.CONFLICT,
                        "Repository '" + coords.owner() + "/" + coords.repo() + "' is empty.",
                        ex
                );
            }
            throw translateGitHubResponseException(ex, "Failed to retrieve Git tree from GitHub");
        } catch (RestClientException ex) {
            throw new GitHubApiException(HttpStatus.BAD_GATEWAY, "Unable to reach GitHub API.", ex);
        }
    }

    private List<GitTreeBlob> traverseNonRecursiveTree(
            String accessToken,
            RepoCoordinates coords,
            String rootTreeSha
    ) {
        List<GitTreeBlob> collectedBlobs = new ArrayList<>();
        Deque<TreeNode> queue = new ArrayDeque<>();
        queue.add(new TreeNode("", rootTreeSha));

        int requests = 0;
        int maxRequests = Math.max(1, indexingProperties.getMaxTreeRequests());

        while (!queue.isEmpty()) {
            if (requests >= maxRequests) {
                throw new GitHubApiException(
                        HttpStatus.BAD_GATEWAY,
                        "Repository tree exceeds configured traversal limit (" + maxRequests + " tree requests)."
                );
            }

            TreeNode current = queue.poll();
            requests++;
            GitTreePayload treePayload = fetchTree(accessToken, coords, current.sha(), false);
            if (treePayload == null || treePayload.tree() == null) {
                continue;
            }

            for (GitTreeEntry entry : treePayload.tree()) {
                if (entry.path() == null || entry.sha() == null) {
                    continue;
                }
                String fullPath = current.prefix().isEmpty()
                        ? entry.path()
                        : current.prefix() + "/" + entry.path();

                if ("blob".equals(entry.type())) {
                    collectedBlobs.add(new GitTreeBlob(
                            fullPath,
                            entry.sha(),
                            entry.size() != null ? entry.size() : 0L
                    ));
                } else if ("tree".equals(entry.type()) && !fileFilter.isExcludedDirectory(fullPath)) {
                    queue.add(new TreeNode(fullPath, entry.sha()));
                }
            }
        }
        return collectedBlobs;
    }

    private Optional<String> decodeUtf8Text(byte[] rawBytes) {
        for (byte b : rawBytes) {
            if (b == 0) {
                return Optional.empty();
            }
        }
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawBytes))
                    .toString();
            return Optional.of(decoded);
        } catch (CharacterCodingException ex) {
            return Optional.empty();
        }
    }

    private RepoCoordinates parseFullName(String fullName) {
        if (fullName == null || !fullName.contains("/")) {
            throw new IllegalArgumentException("Invalid repository fullName: " + fullName);
        }
        String[] parts = fullName.split("/", 2);
        return new RepoCoordinates(parts[0], parts[1]);
    }

    private boolean hasVerifiedRepositoryAccess(GitHubRepoPayload payload, Long authenticatedGithubId) {
        boolean isOwner = payload.owner() != null
                && authenticatedGithubId != null
                && authenticatedGithubId.equals(payload.owner().id());
        if (isOwner) {
            return true;
        }
        GitHubPermissions permissions = payload.permissions();
        return permissions != null
                && (permissions.admin() || permissions.maintain() || permissions.push()
                || permissions.triage() || permissions.pull());
    }

    private RuntimeException translateGitHubResponseException(RestClientResponseException ex, String prefix) {
        int statusCode = ex.getStatusCode().value();
        HttpHeaders headers = ex.getResponseHeaders();
        String remaining = headers != null ? headers.getFirst("X-RateLimit-Remaining") : null;

        if (statusCode == HttpStatus.UNAUTHORIZED.value()) {
            return new GitHubApiException(
                    HttpStatus.UNAUTHORIZED,
                    "GitHub token is expired or revoked. Please sign in with GitHub again.",
                    ex
            );
        }
        if (statusCode == HttpStatus.TOO_MANY_REQUESTS.value()
                || (statusCode == HttpStatus.FORBIDDEN.value() && "0".equals(remaining))) {
            return new GitHubApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "GitHub API rate limit exceeded. Please wait before retrying.",
                    ex
            );
        }
        if (statusCode == HttpStatus.FORBIDDEN.value()) {
            return new GitHubApiException(
                    HttpStatus.FORBIDDEN,
                    "GitHub API access forbidden. Verify repository permissions.",
                    ex
            );
        }
        return new GitHubApiException(
                HttpStatus.BAD_GATEWAY,
                prefix + " (status " + statusCode + ").",
                ex
        );
    }

    private GitHubRepositoryResponse toRepositoryResponse(GitHubRepoPayload payload) {
        return new GitHubRepositoryResponse(
                payload.id(),
                payload.name(),
                payload.fullName(),
                payload.description(),
                payload.isPrivate(),
                payload.defaultBranch() != null && !payload.defaultBranch().isBlank()
                        ? payload.defaultBranch()
                        : "main",
                payload.htmlUrl(),
                payload.language(),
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

    public record GitTreeBlob(String path, String sha, long size) {
    }

    public record RepositoryTreeSnapshot(String commitSha, List<GitTreeBlob> blobs, boolean truncatedFallbackUsed) {
    }

    private record RepoCoordinates(String owner, String repo) {
    }

    private record TreeNode(String prefix, String sha) {
    }

    private record BranchHead(String commitSha, String treeSha) {
    }

    private record PaginationLinks(Integer nextPage, Integer previousPage, Integer lastPage) {
    }

    private record GitHubRepoOwner(@JsonProperty("id") Long id) {
    }

    private record GitHubPermissions(
            @JsonProperty("admin") boolean admin,
            @JsonProperty("maintain") boolean maintain,
            @JsonProperty("push") boolean push,
            @JsonProperty("triage") boolean triage,
            @JsonProperty("pull") boolean pull
    ) {
    }

    private record GitHubRepoPayload(
            @JsonProperty("id") Long id,
            @JsonProperty("name") String name,
            @JsonProperty("full_name") String fullName,
            @JsonProperty("description") String description,
            @JsonProperty("private") boolean isPrivate,
            @JsonProperty("default_branch") String defaultBranch,
            @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("language") String language,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("owner") GitHubRepoOwner owner,
            @JsonProperty("permissions") GitHubPermissions permissions
    ) {
    }

    private record GitBranchPayload(@JsonProperty("commit") GitBranchCommit commit) {
    }

    private record GitBranchCommit(
            @JsonProperty("sha") String sha,
            @JsonProperty("commit") GitCommitMeta commit
    ) {
    }

    private record GitCommitMeta(@JsonProperty("tree") GitTreeRef tree) {
    }

    private record GitTreeRef(@JsonProperty("sha") String sha) {
    }

    private record GitTreePayload(
            @JsonProperty("sha") String sha,
            @JsonProperty("truncated") boolean truncated,
            @JsonProperty("tree") List<GitTreeEntry> tree
    ) {
    }

    private record GitTreeEntry(
            @JsonProperty("path") String path,
            @JsonProperty("type") String type,
            @JsonProperty("sha") String sha,
            @JsonProperty("size") Long size
    ) {
    }

    private record GitBlobPayload(
            @JsonProperty("sha") String sha,
            @JsonProperty("size") Long size,
            @JsonProperty("encoding") String encoding,
            @JsonProperty("content") String content
    ) {
    }
}
