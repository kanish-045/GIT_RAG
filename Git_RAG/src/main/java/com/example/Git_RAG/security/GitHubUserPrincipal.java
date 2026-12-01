package com.example.Git_RAG.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.user.OAuth2User;

import java.io.Serializable;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Session principal representing an authenticated GitHub user without storing OAuth tokens.
 */
public class GitHubUserPrincipal implements OAuth2User, Serializable {

    private static final long serialVersionUID = 1L;

    private final Long userId;
    private final Long githubId;
    private final String username;
    private final Map<String, Object> attributes;
    private final Collection<? extends GrantedAuthority> authorities;

    public GitHubUserPrincipal(
            Long userId,
            Long githubId,
            String username,
            Map<String, Object> attributes,
            Collection<? extends GrantedAuthority> authorities
    ) {
        this.userId = userId;
        this.githubId = githubId;
        this.username = username;
        this.attributes = Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        this.authorities = Collections.unmodifiableCollection(authorities);
    }

    public Long getUserId() {
        return userId;
    }

    public Long getGithubId() {
        return githubId;
    }

    public String getUsername() {
        return username;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getName() {
        return String.valueOf(githubId);
    }
}
