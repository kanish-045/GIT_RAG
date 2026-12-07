package com.example.Git_RAG.repository;

import com.example.Git_RAG.entity.ConversationMessage;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Persistence operations for {@link ConversationMessage}.
 * Provides both conversation-scoped queries and defense-in-depth user+repository-scoped queries.
 */
public interface ConversationMessageRepository extends Repository<ConversationMessage, Long> {

    ConversationMessage save(ConversationMessage message);

    <S extends ConversationMessage> List<S> saveAll(Iterable<S> messages);

    List<ConversationMessage> findAllByConversationIdOrderBySequenceNumberAsc(Long conversationId);

    List<ConversationMessage> findAllByConversationIdAndConversationUserIdAndConversationConnectedRepositoryIdOrderBySequenceNumberAsc(
            Long conversationId,
            Long userId,
            Long connectedRepositoryId
    );

    long countByConversationId(Long conversationId);

    long countByConversationIdAndConversationUserIdAndConversationConnectedRepositoryId(
            Long conversationId,
            Long userId,
            Long connectedRepositoryId
    );

    @Query("SELECT COALESCE(MAX(m.sequenceNumber), 0) FROM ConversationMessage m WHERE m.conversation.id = :conversationId")
    int findMaxSequenceNumberByConversationId(@Param("conversationId") Long conversationId);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            DELETE FROM ConversationMessage m
            WHERE m.conversation.id IN (
                SELECT c.id
                FROM Conversation c
                WHERE c.connectedRepository.id = :connectedRepositoryId
            )
            """)
    int deleteAllByConnectedRepositoryId(@Param("connectedRepositoryId") Long connectedRepositoryId);
}
