package com.example.Git_RAG.repository;

import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.IndexingStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Persistence operations for {@link ConnectedRepository}.
 */
public interface ConnectedRepositoryRepository extends JpaRepository<ConnectedRepository, Long> {

    List<ConnectedRepository> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    Optional<ConnectedRepository> findByIdAndUserId(Long id, Long userId);

    boolean existsByUserIdAndGithubRepoId(Long userId, Long githubRepoId);

    /**
     * Atomically transitions the repository to INDEXING only if it is not already INDEXING,
     * preventing simultaneous duplicate indexing jobs for the same repository.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE ConnectedRepository r
            SET r.indexingStatus = :indexingStatus, r.indexingError = null
            WHERE r.id = :id AND r.user.id = :userId AND r.indexingStatus <> :indexingStatus
            """)
    int transitionToIndexingIfNotRunning(
            @Param("id") Long id,
            @Param("userId") Long userId,
            @Param("indexingStatus") IndexingStatus indexingStatus
    );
}
