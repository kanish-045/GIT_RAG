package com.example.Git_RAG.repository;

import com.example.Git_RAG.entity.IndexedFile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;

import java.util.List;
import java.util.Optional;

/**
 * Persistence operations for {@link IndexedFile}.
 */
public interface IndexedFileRepository extends JpaRepository<IndexedFile, Long> {

    List<IndexedFile> findAllByConnectedRepositoryIdOrderByFilePathAsc(Long connectedRepositoryId);

    Optional<IndexedFile> findByIdAndConnectedRepositoryId(Long id, Long connectedRepositoryId);

    long countByConnectedRepositoryId(Long connectedRepositoryId);

    @Modifying
    void deleteAllByConnectedRepositoryId(Long connectedRepositoryId);
}
