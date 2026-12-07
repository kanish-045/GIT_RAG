package com.example.Git_RAG.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Extracted source-code or documentation file belonging to an indexed
 * {@link ConnectedRepository}.
 */
@Entity
@Table(name = "indexed_files", uniqueConstraints = {
                @UniqueConstraint(name = "uk_indexed_file_repo_path", columnNames = { "connected_repository_id",
                                "file_path" })
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IndexedFile {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;

        @ManyToOne(fetch = FetchType.LAZY, optional = false)
        @JoinColumn(name = "connected_repository_id", nullable = false, foreignKey = @ForeignKey(name = "fk_indexed_file_connected_repo"))
        private ConnectedRepository connectedRepository;

        @Column(name = "file_path", nullable = false, length = 1024)
        private String filePath;

        @Column(name = "file_name", nullable = false, length = 255)
        private String fileName;

        @Column(name = "file_extension", nullable = false, length = 50)
        private String fileExtension;

        @Column(name = "file_size", nullable = false)
        private Long fileSize;

        @Column(name = "github_blob_sha", nullable = false, length = 64)
        private String githubBlobSha;

        @Column(name = "language", nullable = false, length = 50)
        private String language;

        @Column(name = "content", columnDefinition = "TEXT", nullable = false)
        private String content;

        @Column(name = "created_at", nullable = false, updatable = false)
        private Instant createdAt;

        @Column(name = "updated_at", nullable = false)
        private Instant updatedAt;

        @PrePersist
        protected void onCreate() {
                Instant now = Instant.now();
                this.createdAt = now;
                this.updatedAt = now;
        }

        @PreUpdate
        protected void onUpdate() {
                this.updatedAt = Instant.now();
        }
}
