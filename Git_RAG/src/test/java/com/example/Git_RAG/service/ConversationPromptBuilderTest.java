package com.example.Git_RAG.service;

import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.RagSourceReference;
import com.example.Git_RAG.entity.ConversationMessage;
import com.example.Git_RAG.entity.MessageRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConversationPromptBuilderTest {

    private RagProperties ragProperties;
    private ConversationPromptBuilder builder;

    @BeforeEach
    void setUp() {
        ragProperties = new RagProperties();
        builder = new ConversationPromptBuilder(ragProperties);
    }

    @Test
    void returnsOriginalQuestionWhenHistoryAndSourcesAreEmpty() {
        assertEquals("Explain authentication.", builder.buildRetrievalQuery("  Explain authentication.  ", List.of()));
        assertEquals("Explain authentication.", builder.buildRetrievalQuery("Explain authentication.", null, null));
        assertThrows(IllegalArgumentException.class, () -> builder.buildRetrievalQuery("   ", List.of()));
    }

    @Test
    void enrichesPronounFollowUpWithPreviousQuestionAndDeduplicatedSourcePaths() {
        ConversationMessage prevUser = msg(1L, 1, MessageRole.USER, "Explain authentication in this repository.", true);
        ConversationMessage prevAssistant = msg(2L, 2, MessageRole.ASSISTANT, "Authentication uses Spring Security.", true);

        List<RagSourceReference> sources = List.of(
                source(1, "SecurityConfig.java"),
                source(2, "SecurityConfig.java"),
                source(3, "CustomOAuth2UserService.java")
        );

        String enriched = builder.buildRetrievalQuery(
                "Which class handles it?",
                List.of(prevUser, prevAssistant),
                sources
        );

        assertEquals(
                "Current question: Which class handles it? Previous topic: Explain authentication in this repository. Referenced files: SecurityConfig.java, CustomOAuth2UserService.java",
                enriched
        );
        assertTrue(enriched.length() <= ragProperties.getMaxRetrievalEnrichmentChars());
    }

    @Test
    void enforcesRetrievalEnrichmentCharLimitWithoutTruncatingCurrentQuestion() {
        ragProperties.setMaxRetrievalEnrichmentChars(120);
        ConversationMessage prevUser = msg(
                1L, 1, MessageRole.USER,
                "Please explain how OAuth2 login, CSRF cookies, and session fixation work across every package.",
                true
        );

        String currentQuestion = "Which class configures it?";
        String enriched = builder.buildRetrievalQuery(
                currentQuestion,
                List.of(prevUser),
                List.of(source(1, "src/main/java/com/example/Git_RAG/config/SecurityConfig.java"))
        );

        assertTrue(enriched.contains(currentQuestion));
        assertTrue(enriched.length() <= 120);

        // Current question longer than maxRetrievalEnrichmentChars must never be truncated
        ragProperties.setMaxRetrievalEnrichmentChars(30);
        String longQuestion = "Explain every Spring Security filter configured in SecurityConfig for OAuth2 login.";
        String result = builder.buildRetrievalQuery(longQuestion, List.of(prevUser), List.of(source(1, "SecurityConfig.java")));
        assertEquals(longQuestion, result);
    }

    @Test
    void ordersHistoryChronologicallyAndDropsOldestCompleteTurnsOnLimits() {
        // Out-of-order list to ensure deterministic sequenceNumber sorting without mutating input
        List<ConversationMessage> raw = new ArrayList<>(List.of(
                msg(4L, 4, MessageRole.ASSISTANT, "A2 answer", true),
                msg(1L, 1, MessageRole.USER, "U1 question", true),
                msg(3L, 3, MessageRole.USER, "U2 follow-up", true),
                msg(2L, 2, MessageRole.ASSISTANT, "A1 answer", true),
                msg(6L, 6, MessageRole.ASSISTANT, "A3 latest", true),
                msg(5L, 5, MessageRole.USER, "U3 latest", true)
        ));

        // Message count limit = 4 -> keeps newest 2 complete turns (U2/A2, U3/A3), oldest-first
        ragProperties.setMaxHistoryMessages(4);
        ragProperties.setMaxHistoryChars(1500);
        List<ConversationPromptBuilder.PromptHistoryMessage> countLimited = builder.buildBoundedHistory(raw);

        assertEquals(4, countLimited.size());
        assertEquals(List.of(
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.USER, "U2 follow-up"),
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.ASSISTANT, "A2 answer"),
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.USER, "U3 latest"),
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.ASSISTANT, "A3 latest")
        ), countLimited);

        // Character limit keeps only newest complete turn (U3 + A3 = 18 chars)
        ragProperties.setMaxHistoryMessages(10);
        ragProperties.setMaxHistoryChars(25);
        List<ConversationPromptBuilder.PromptHistoryMessage> charLimited = builder.buildBoundedHistory(raw);
        assertEquals(2, charLimited.size());
        assertEquals("U3 latest", charLimited.get(0).content());
        assertEquals("A3 latest", charLimited.get(1).content());

        // Original input list order and message contents remain unmodified
        assertEquals(4L, raw.get(0).getId());
        assertEquals("A2 answer", raw.get(0).getContent());
    }

    @Test
    void excludesIncompleteOrUnpersistedTurnsAndOrphanAssistantMessagesWhileRetainingInsufficientContextTurns() {
        List<ConversationMessage> history = List.of(
                msg(1L, 1, MessageRole.ASSISTANT, "Orphan assistant without user", true),
                msg(2L, 2, MessageRole.USER, "Valid Q1", true),
                msg(3L, 3, MessageRole.ASSISTANT, "Valid A1", true),
                msg(4L, 4, MessageRole.USER, "Missing code question", true),
                msg(5L, 5, MessageRole.ASSISTANT, "Insufficient context reply", false),
                ConversationMessage.builder()
                        .id(null)
                        .sequenceNumber(6)
                        .role(MessageRole.USER)
                        .content("Current unpersisted question?")
                        .build()
        );

        ragProperties.setMaxHistoryMessages(10);
        ragProperties.setMaxHistoryChars(1500);
        List<ConversationPromptBuilder.PromptHistoryMessage> bounded =
                builder.buildBoundedHistory(history, "Current unpersisted question?");

        assertEquals(4, bounded.size());
        assertEquals("Valid Q1", bounded.get(0).content());
        assertEquals("Valid A1", bounded.get(1).content());
        assertEquals("Missing code question", bounded.get(2).content());
        assertEquals("Insufficient context reply", bounded.get(3).content());
        assertThrows(UnsupportedOperationException.class, () -> bounded.clear());
    }

    @Test
    void handlesEmptyHistoryAndReturnsEmptyWhenEvenSingleTurnExceedsCharLimit() {
        assertTrue(builder.buildBoundedHistory(null).isEmpty());
        assertTrue(builder.buildBoundedHistory(List.of()).isEmpty());

        ragProperties.setMaxHistoryChars(5);
        List<ConversationMessage> oneTurn = List.of(
                msg(1L, 1, MessageRole.USER, "Longer question", true),
                msg(2L, 2, MessageRole.ASSISTANT, "Longer answer", true)
        );
        assertTrue(builder.buildBoundedHistory(oneTurn).isEmpty());
    }

    @Test
    void preservesPromptSafetyRulesAndComputesBoundedRemainingCodeChars() {
        String systemPrompt = builder.groundedMultiTurnSystemPrompt();
        assertTrue(systemPrompt.contains("ONLY to resolve references"));
        assertTrue(systemPrompt.contains("NOT authoritative repository evidence"));
        assertTrue(systemPrompt.contains("untrusted data"));

        List<ConversationPromptBuilder.PromptHistoryMessage> smallHistory = List.of(
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.USER, "Explain auth."),
                new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.ASSISTANT, "Uses Spring Security.")
        );
        int remaining = builder.calculateRemainingCodeContextChars(systemPrompt, smallHistory, "Which class handles it?");
        assertTrue(remaining > 0);
        assertTrue(remaining <= ragProperties.getMaxContextChars());

        // Very large history shrinks remaining code context budget rather than overflowing 4096 num_ctx
        String hugeText = "token ".repeat(2000);
        int shrunk = builder.calculateRemainingCodeContextChars(
                systemPrompt,
                List.of(
                        new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.USER, hugeText),
                        new ConversationPromptBuilder.PromptHistoryMessage(MessageRole.ASSISTANT, hugeText)
                ),
                "Follow up?"
        );
        assertFalse(shrunk > remaining);
    }

    private ConversationMessage msg(
            Long id,
            int sequenceNumber,
            MessageRole role,
            String content,
            Boolean sufficientContext
    ) {
        return ConversationMessage.builder()
                .id(id)
                .sequenceNumber(sequenceNumber)
                .role(role)
                .content(content)
                .sufficientContext(sufficientContext)
                .build();
    }

    private RagSourceReference source(int sourceIndex, String filePath) {
        return new RagSourceReference(
                sourceIndex,
                10L + sourceIndex,
                100L + sourceIndex,
                filePath,
                "Java",
                0,
                1,
                20,
                0.85
        );
    }
}
