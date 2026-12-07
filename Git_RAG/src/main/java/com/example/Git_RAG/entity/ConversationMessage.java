package com.example.Git_RAG.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Persisted user or assistant turn belonging to a {@link Conversation}, ordered strictly by {@code sequenceNumber}.
 */
@Entity
@Table(
        name = "conversation_messages",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_conv_msg_conversation_seq",
                        columnNames = {"conversation_id", "sequence_number"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_conv_msg_conversation_seq",
                        columnList = "conversation_id, sequence_number"
                )
        },
        check = {
                @CheckConstraint(
                        name = "chk_conv_msg_role",
                        constraint = "role IN ('USER', 'ASSISTANT')"
                ),
                @CheckConstraint(
                        name = "chk_conv_msg_seq_positive",
                        constraint = "sequence_number >= 1"
                )
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ConversationMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "conversation_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_conv_msg_conversation")
    )
    private Conversation conversation;

    @Column(name = "sequence_number", nullable = false)
    private Integer sequenceNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private MessageRole role;

    @Column(name = "content", columnDefinition = "TEXT", nullable = false)
    private String content;

    @Column(name = "retrieval_query", columnDefinition = "TEXT")
    private String retrievalQuery;

    @Column(name = "sufficient_context")
    private Boolean sufficientContext;

    @Column(name = "model", length = 100)
    private String model;

    @Column(name = "sources_json", columnDefinition = "TEXT")
    private String sourcesJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }
}
