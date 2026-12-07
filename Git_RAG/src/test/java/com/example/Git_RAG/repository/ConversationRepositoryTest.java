package com.example.Git_RAG.repository;

import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.Conversation;
import com.example.Git_RAG.entity.ConversationMessage;
import com.example.Git_RAG.entity.IndexingStatus;
import com.example.Git_RAG.entity.MessageRole;
import com.example.Git_RAG.entity.RepositoryVisibility;
import com.example.Git_RAG.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class ConversationRepositoryTest {

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationMessageRepository conversationMessageRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ConnectedRepositoryRepository connectedRepositoryRepository;

    @Autowired
    private EntityManager entityManager;

    private User alice;
    private User bob;
    private ConnectedRepository aliceRepoOne;
    private ConnectedRepository aliceRepoTwo;
    private ConnectedRepository bobRepo;

    @BeforeEach
    void setUp() {
        alice = userRepository.save(User.builder()
                .githubId(1001L)
                .username("alice")
                .name("Alice")
                .email("alice@example.com")
                .encryptedAccessToken("enc-alice")
                .build());

        bob = userRepository.save(User.builder()
                .githubId(2002L)
                .username("bob")
                .name("Bob")
                .email("bob@example.com")
                .encryptedAccessToken("enc-bob")
                .build());

        aliceRepoOne = saveRepo(alice, 101L, "alice/repo-one");
        aliceRepoTwo = saveRepo(alice, 102L, "alice/repo-two");
        bobRepo = saveRepo(bob, 201L, "bob/repo");
    }

    @Test
    void persistsConversationScopedToUserAndRepositoryAndListsByUpdatedAtDesc() throws Exception {
        Conversation older = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("First topic")
                .build());
        entityManager.flush();

        Thread.sleep(15);

        Conversation newer = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Second topic")
                .build());
        conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoTwo)
                .title("Other repo topic")
                .build());
        conversationRepository.save(Conversation.builder()
                .user(bob)
                .connectedRepository(bobRepo)
                .title("Bob topic")
                .build());
        entityManager.flush();
        entityManager.clear();

        assertNotNull(older.getId());
        assertNotNull(older.getCreatedAt());
        assertNotNull(older.getUpdatedAt());
        assertEquals(0L, older.getVersion());

        Optional<Conversation> foundOwned = conversationRepository.findByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), alice.getId(), aliceRepoOne.getId()
        );
        assertTrue(foundOwned.isPresent());
        assertEquals("First topic", foundOwned.get().getTitle());
        assertEquals(alice.getId(), foundOwned.get().getUser().getId());
        assertEquals(aliceRepoOne.getId(), foundOwned.get().getConnectedRepository().getId());

        // Cross-user and cross-repository isolation checks
        assertTrue(conversationRepository.findByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), bob.getId(), aliceRepoOne.getId()).isEmpty());
        assertTrue(conversationRepository.findByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), alice.getId(), aliceRepoTwo.getId()).isEmpty());

        assertTrue(conversationRepository.existsByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), alice.getId(), aliceRepoOne.getId()));
        assertFalse(conversationRepository.existsByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), bob.getId(), aliceRepoOne.getId()));
        assertFalse(conversationRepository.existsByIdAndUserIdAndConnectedRepositoryId(
                older.getId(), alice.getId(), aliceRepoTwo.getId()));

        List<Conversation> ordered = conversationRepository
                .findAllByUserIdAndConnectedRepositoryIdOrderByUpdatedAtDescIdDesc(
                        alice.getId(), aliceRepoOne.getId()
                );
        assertEquals(2, ordered.size());
        assertEquals(newer.getId(), ordered.get(0).getId());
        assertEquals(older.getId(), ordered.get(1).getId());
    }

    @Test
    void persistsAndRetrievesMessagesInAscendingSequenceOrderAndCountsMessages() {
        Conversation conversation = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Auth Q&A")
                .build());

        ConversationMessage third = ConversationMessage.builder()
                .conversation(conversation)
                .sequenceNumber(3)
                .role(MessageRole.USER)
                .content("Which class handles it?")
                .retrievalQuery("Which class handles authentication in SecurityConfig?")
                .build();
        ConversationMessage first = ConversationMessage.builder()
                .conversation(conversation)
                .sequenceNumber(1)
                .role(MessageRole.USER)
                .content("Explain authentication.")
                .retrievalQuery("Explain authentication.")
                .build();
        ConversationMessage second = ConversationMessage.builder()
                .conversation(conversation)
                .sequenceNumber(2)
                .role(MessageRole.ASSISTANT)
                .content("Authentication uses Spring Security [SOURCE 1].")
                .sufficientContext(true)
                .model("qwen2.5-coder:1.5b")
                .sourcesJson("[{\"sourceIndex\":1}]")
                .build();

        conversationMessageRepository.saveAll(List.of(third, first, second));
        entityManager.flush();
        entityManager.clear();

        List<ConversationMessage> ordered = conversationMessageRepository
                .findAllByConversationIdOrderBySequenceNumberAsc(conversation.getId());
        assertEquals(3, ordered.size());
        assertEquals(1, ordered.get(0).getSequenceNumber());
        assertEquals(MessageRole.USER, ordered.get(0).getRole());
        assertEquals(2, ordered.get(1).getSequenceNumber());
        assertEquals(MessageRole.ASSISTANT, ordered.get(1).getRole());
        assertEquals(Boolean.TRUE, ordered.get(1).getSufficientContext());
        assertEquals("qwen2.5-coder:1.5b", ordered.get(1).getModel());
        assertEquals(3, ordered.get(2).getSequenceNumber());

        List<ConversationMessage> scopedOrdered = conversationMessageRepository
                .findAllByConversationIdAndConversationUserIdAndConversationConnectedRepositoryIdOrderBySequenceNumberAsc(
                        conversation.getId(), alice.getId(), aliceRepoOne.getId()
                );
        assertEquals(3, scopedOrdered.size());

        assertTrue(conversationMessageRepository
                .findAllByConversationIdAndConversationUserIdAndConversationConnectedRepositoryIdOrderBySequenceNumberAsc(
                        conversation.getId(), bob.getId(), aliceRepoOne.getId()
                ).isEmpty());

        assertEquals(3L, conversationMessageRepository.countByConversationId(conversation.getId()));
        assertEquals(3L, conversationMessageRepository
                .countByConversationIdAndConversationUserIdAndConversationConnectedRepositoryId(
                        conversation.getId(), alice.getId(), aliceRepoOne.getId()
                ));
        assertEquals(0L, conversationMessageRepository
                .countByConversationIdAndConversationUserIdAndConversationConnectedRepositoryId(
                        conversation.getId(), bob.getId(), aliceRepoOne.getId()
                ));
        assertEquals(3, conversationMessageRepository.findMaxSequenceNumberByConversationId(conversation.getId()));
    }

    @Test
    void enforcesUniqueSequenceNumberConstraint() {
        Conversation conversation = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Unique sequence test")
                .build());

        conversationMessageRepository.save(ConversationMessage.builder()
                .conversation(conversation)
                .sequenceNumber(1)
                .role(MessageRole.USER)
                .content("First question")
                .build());
        entityManager.flush();

        assertThrows(DataIntegrityViolationException.class, () -> {
            conversationMessageRepository.save(ConversationMessage.builder()
                    .conversation(conversation)
                    .sequenceNumber(1)
                    .role(MessageRole.ASSISTANT)
                    .content("Duplicate sequence number")
                    .build());
            entityManager.flush();
        });
    }

    @Test
    void enforcesPositiveSequenceNumberCheckConstraint() {
        Conversation conversation = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Sequence check test")
                .build());
        entityManager.flush();

        assertThrows(DataIntegrityViolationException.class, () -> {
            conversationMessageRepository.save(ConversationMessage.builder()
                    .conversation(conversation)
                    .sequenceNumber(0)
                    .role(MessageRole.USER)
                    .content("Zero sequence should fail check constraint")
                    .build());
            entityManager.flush();
        });
    }

    @Test
    void enforcesValidMessageRoleCheckConstraint() {
        Conversation conversation = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Role check test")
                .build());
        entityManager.flush();

        assertThrows(PersistenceException.class, () -> {
            entityManager.createNativeQuery("""
                    INSERT INTO conversation_messages
                        (conversation_id, sequence_number, role, content, created_at)
                    VALUES (:convId, 1, 'SYSTEM', 'Invalid role', CURRENT_TIMESTAMP)
                    """)
                    .setParameter("convId", conversation.getId())
                    .executeUpdate();
            entityManager.flush();
        });
    }

    @Test
    void deletesConversationWithMessagesAndSupportsRepositoryTeardown() {
        Conversation conv1 = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Delete single conversation")
                .build());
        Conversation conv2 = conversationRepository.save(Conversation.builder()
                .user(alice)
                .connectedRepository(aliceRepoOne)
                .title("Delete with repository")
                .build());

        conversationMessageRepository.save(ConversationMessage.builder()
                .conversation(conv1)
                .sequenceNumber(1)
                .role(MessageRole.USER)
                .content("Message inside conv1")
                .build());
        conversationMessageRepository.save(ConversationMessage.builder()
                .conversation(conv2)
                .sequenceNumber(1)
                .role(MessageRole.USER)
                .content("Message inside conv2")
                .build());
        entityManager.flush();
        entityManager.clear();

        long deletedCount = conversationRepository.deleteByIdAndUserIdAndConnectedRepositoryId(
                conv1.getId(), alice.getId(), aliceRepoOne.getId()
        );
        entityManager.flush();
        entityManager.clear();

        assertEquals(1L, deletedCount);
        assertFalse(conversationRepository.existsByIdAndUserIdAndConnectedRepositoryId(
                conv1.getId(), alice.getId(), aliceRepoOne.getId()
        ));
        assertEquals(0L, conversationMessageRepository.countByConversationId(conv1.getId()));
        assertEquals(1L, conversationMessageRepository.countByConversationId(conv2.getId()));

        // Bulk repository teardown sequence matching ConnectedRepositoryService.disconnectRepository
        int deletedMessages = conversationMessageRepository.deleteAllByConnectedRepositoryId(aliceRepoOne.getId());
        long deletedConversations = conversationRepository.deleteAllByConnectedRepositoryId(aliceRepoOne.getId());
        entityManager.flush();

        assertEquals(1, deletedMessages);
        assertEquals(1L, deletedConversations);
        assertTrue(conversationRepository
                .findAllByUserIdAndConnectedRepositoryIdOrderByUpdatedAtDescIdDesc(
                        alice.getId(), aliceRepoOne.getId()
                ).isEmpty());
    }

    private ConnectedRepository saveRepo(User owner, Long githubRepoId, String fullName) {
        return connectedRepositoryRepository.save(ConnectedRepository.builder()
                .user(owner)
                .githubRepoId(githubRepoId)
                .name(fullName.substring(fullName.indexOf('/') + 1))
                .fullName(fullName)
                .htmlUrl("https://github.com/" + fullName)
                .defaultBranch("main")
                .visibility(RepositoryVisibility.PUBLIC)
                .indexingStatus(IndexingStatus.INDEXED)
                .githubUpdatedAt(Instant.now())
                .build());
    }
}
