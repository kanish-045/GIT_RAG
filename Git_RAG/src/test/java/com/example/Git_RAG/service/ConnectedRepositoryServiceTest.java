package com.example.Git_RAG.service;

import com.example.Git_RAG.dto.ConnectedRepositoryResponse;
import com.example.Git_RAG.dto.GitHubRepositoryResponse;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.Conversation;
import com.example.Git_RAG.entity.ConversationMessage;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.MessageRole;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.DuplicateResourceException;
import com.example.Git_RAG.exception.ForbiddenException;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.ConnectedRepositoryRepository;
import com.example.Git_RAG.repository.ConversationMessageRepository;
import com.example.Git_RAG.repository.ConversationRepository;
import com.example.Git_RAG.repository.IndexedFileRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
class ConnectedRepositoryServiceTest {

    @Autowired
    private ConnectedRepositoryService connectedRepositoryService;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private ConversationMessageRepository conversationMessageRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserService userService;

    @MockitoBean
    private GitHubService gitHubService;

    private User alice;
    private User bob;

    @BeforeEach
    void setUp() {
        for (ConnectedRepository repo : connectedRepositoryRepository.findAll()) {
            conversationMessageRepository.deleteAllByConnectedRepositoryId(repo.getId());
            conversationRepository.deleteAllByConnectedRepositoryId(repo.getId());
        }
        indexedFileRepository.deleteAll();
        connectedRepositoryRepository.deleteAll();
        userRepository.deleteAll();

        alice = userService.upsertGitHubUser(
                1001L,
                "alice",
                "Alice",
                "alice@example.com",
                "https://avatars.githubusercontent.com/u/1001",
                "gho_alice_token"
        );
        bob = userService.upsertGitHubUser(
                2002L,
                "bob",
                "Bob",
                "bob@example.com",
                "https://avatars.githubusercontent.com/u/2002",
                "gho_bob_token"
        );
    }

    @Test
    void connectsRepositoriesWithNotIndexedStatusAndPreventsDuplicates() {
        GitHubRepositoryResponse repoOne = new GitHubRepositoryResponse(
                501L,
                "alpha",
                "alice/alpha",
                "Alpha repo",
                false,
                "main",
                "https://github.com/alice/alpha",
                "Java",
                Instant.parse("2026-02-01T12:00:00Z")
        );
        GitHubRepositoryResponse repoTwo = new GitHubRepositoryResponse(
                502L,
                "beta",
                "alice/beta",
                "Beta repo",
                true,
                "develop",
                "https://github.com/alice/beta",
                "TypeScript",
                Instant.parse("2026-02-02T12:00:00Z")
        );

        when(gitHubService.getVerifiedRepositoryById(alice.getId(), alice.getGithubId(), 501L))
                .thenReturn(repoOne);
        when(gitHubService.getVerifiedRepositoryById(alice.getId(), alice.getGithubId(), 502L))
                .thenReturn(repoTwo);

        List<ConnectedRepositoryResponse> created = connectedRepositoryService.connectRepositories(
                alice.getId(),
                alice.getGithubId(),
                List.of(501L, 502L, 501L)
        );

        assertEquals(2, created.size());
        assertEquals(IndexingStatus.NOT_INDEXED, created.get(0).indexingStatus());
        assertEquals(RepositoryVisibility.PUBLIC, created.get(0).visibility());
        assertEquals(RepositoryVisibility.PRIVATE, created.get(1).visibility());
        assertEquals("Java", created.get(0).language());

        assertThrows(
                DuplicateResourceException.class,
                () -> connectedRepositoryService.connectRepositories(
                        alice.getId(),
                        alice.getGithubId(),
                        List.of(501L)
                )
        );
    }

    @Test
    void enforcesPerUserOwnershipOnReadAndDelete() {
        GitHubRepositoryResponse repoOne = new GitHubRepositoryResponse(
                601L,
                "secret-project",
                "alice/secret-project",
                "Private",
                true,
                "main",
                "https://github.com/alice/secret-project",
                "Java",
                Instant.parse("2026-02-01T12:00:00Z")
        );
        when(gitHubService.getVerifiedRepositoryById(alice.getId(), alice.getGithubId(), 601L))
                .thenReturn(repoOne);

        ConnectedRepositoryResponse saved = connectedRepositoryService.connectRepositories(
                alice.getId(),
                alice.getGithubId(),
                List.of(601L)
        ).getFirst();

        assertEquals(1, connectedRepositoryService.getConnectedRepositories(alice.getId()).size());
        assertEquals(0, connectedRepositoryService.getConnectedRepositories(bob.getId()).size());

        assertThrows(
                ForbiddenException.class,
                () -> connectedRepositoryService.getConnectedRepository(bob.getId(), saved.id())
        );
        assertThrows(
                ForbiddenException.class,
                () -> connectedRepositoryService.disconnectRepository(bob.getId(), saved.id())
        );

        connectedRepositoryService.disconnectRepository(alice.getId(), saved.id());
        assertThrows(
                ResourceNotFoundException.class,
                () -> connectedRepositoryService.getConnectedRepository(alice.getId(), saved.id())
        );
    }

    @Test
    void disconnectRepositoryCleansUpConversationsAndMessagesWithoutForeignKeyError() {
        GitHubRepositoryResponse repo = new GitHubRepositoryResponse(
                701L,
                "chat-repo",
                "alice/chat-repo",
                "Repo with conversations",
                false,
                "main",
                "https://github.com/alice/chat-repo",
                "Java",
                Instant.parse("2026-02-01T12:00:00Z")
        );
        when(gitHubService.getVerifiedRepositoryById(alice.getId(), alice.getGithubId(), 701L))
                .thenReturn(repo);

        ConnectedRepositoryResponse saved = connectedRepositoryService.connectRepositories(
                alice.getId(),
                alice.getGithubId(),
                List.of(701L)
        ).getFirst();

        ConnectedRepository repoEntity = connectedRepositoryRepository.findByIdAndUserId(saved.id(), alice.getId())
                .orElseThrow();

        Conversation conversation = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(repoEntity)
                .title("Repo architecture")
                .build());
        conversationMessageRepository.save(ConversationMessage.builder()
                .conversation(conversation)
                .sequenceNumber(1)
                .role(MessageRole.USER)
                .content("Explain entry point")
                .build());

        connectedRepositoryService.disconnectRepository(alice.getId(), saved.id());

        assertEquals(0L, conversationMessageRepository.countByConversationId(conversation.getId()));
        assertEquals(0, conversationRepository
                .findAllByUserIdAndConnectedRepositoryIdOrderByUpdatedAtDescIdDesc(alice.getId(), saved.id())
                .size());
    }
}
