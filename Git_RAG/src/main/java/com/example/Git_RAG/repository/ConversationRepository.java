package com.example.Git_RAG.repository;

import com.example.Git_RAG.entity.Conversation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Persistence operations for {@link Conversation}.
 * Deliberately omits unscoped {@code findById(Long)} so application callers must always supply user and repository scope.
 */
public interface ConversationRepository extends Repository<Conversation, Long> {

    Conversation save(Conversation conversation);

    Optional<Conversation> findByIdAndUserIdAndConnectedRepositoryId(
            Long id,
            Long userId,
            Long connectedRepositoryId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT c
            FROM Conversation c
            WHERE c.id = :id
              AND c.user.id = :userId
              AND c.connectedRepository.id = :connectedRepositoryId
            """)
    Optional<Conversation> findOwnedForUpdate(
            @Param("id") Long id,
            @Param("userId") Long userId,
            @Param("connectedRepositoryId") Long connectedRepositoryId
    );

    List<Conversation> findAllByUserIdAndConnectedRepositoryIdOrderByUpdatedAtDescIdDesc(
            Long userId,
            Long connectedRepositoryId
    );

    boolean existsByIdAndUserIdAndConnectedRepositoryId(
            Long id,
            Long userId,
            Long connectedRepositoryId
    );

    @Transactional
    void delete(Conversation conversation);

    @Transactional
    long deleteByIdAndUserIdAndConnectedRepositoryId(
            Long id,
            Long userId,
            Long connectedRepositoryId
    );

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM Conversation c WHERE c.connectedRepository.id = :connectedRepositoryId")
    long deleteAllByConnectedRepositoryId(@Param("connectedRepositoryId") Long connectedRepositoryId);
}
