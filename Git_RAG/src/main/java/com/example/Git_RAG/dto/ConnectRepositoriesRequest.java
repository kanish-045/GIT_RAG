package com.example.Git_RAG.dto;

import java.util.List;

/**
 * Request body for connecting one or more verified GitHub repositories to the user's workspace.
 */
public record ConnectRepositoriesRequest(List<Long> githubRepoIds) {
}
