package com.example.Git_RAG.dto;

import java.util.List;

/**
 * Response payload after processing and persisting a user question and assistant reply in a conversation.
 */
public record SendConversationMessageResponse(
        Long conversationId,
        Long repositoryId,
        String repositoryFullName,
        Long userMessageId,
        Long assistantMessageId,
        int userSequenceNumber,
        int assistantSequenceNumber,
        String question,
        String answer,
        boolean sufficientContext,
        String model,
        List<RagSourceReference> sources
) {
}
