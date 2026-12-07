package com.example.Git_RAG.service;

import com.example.Git_RAG.config.RagProperties;
import com.example.Git_RAG.dto.AskRepositoryRequest;
import com.example.Git_RAG.dto.ChatMessage;
import com.example.Git_RAG.dto.ConversationDetailResponse;
import com.example.Git_RAG.dto.ConversationMessageResponse;
import com.example.Git_RAG.dto.ConversationSummaryResponse;
import com.example.Git_RAG.dto.CreateConversationRequest;
import com.example.Git_RAG.dto.RagSourceReference;
import com.example.Git_RAG.dto.RetrievedChunk;
import com.example.Git_RAG.dto.SendConversationMessageResponse;
import com.example.Git_RAG.entity.ConnectedRepository;
import com.example.Git_RAG.entity.Conversation;
import com.example.Git_RAG.entity.ConversationMessage;
import com.example.Git_RAG.entity.MessageRole;
import com.example.Git_RAG.entity.User;
import com.example.Git_RAG.exception.ResourceNotFoundException;
import com.example.Git_RAG.repository.ConversationMessageRepository;
import com.example.Git_RAG.repository.ConversationRepository;
import com.example.Git_RAG.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages user-and-repository-scoped conversations and orchestrates conversation-aware RAG turns.
 * Intentionally keeps embedding and Ollama generation calls outside any database transaction.
 */
@Service
public class ConversationService {

    static final String DEFAULT_CONVERSATION_TITLE = "New conversation";
    private static final int MAX_TITLE_LENGTH = 200;
    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);
    private static final TypeReference<List<RagSourceReference>> SOURCE_LIST_TYPE = new TypeReference<>() {};

    private final ConnectedRepositoryService connectedRepositoryService;
    private final UserRepository userRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMessageRepository conversationMessageRepository;
    private final ConversationPromptBuilder conversationPromptBuilder;
    private final EmbeddingService embeddingService;
    private final RagQueryService ragQueryService;
    private final RagContextBuilder ragContextBuilder;
    private final OllamaChatClient ollamaChatClient;
    private final RagProperties ragProperties;
    private final TransactionOperations readTransaction;
    private final TransactionOperations writeTransaction;
    private final ObjectMapper objectMapper;

    @Autowired
    public ConversationService(
            ConnectedRepositoryService connectedRepositoryService,
            UserRepository userRepository,
            ConversationRepository conversationRepository,
            ConversationMessageRepository conversationMessageRepository,
            ConversationPromptBuilder conversationPromptBuilder,
            EmbeddingService embeddingService,
            RagQueryService ragQueryService,
            RagContextBuilder ragContextBuilder,
            OllamaChatClient ollamaChatClient,
            RagProperties ragProperties,
            PlatformTransactionManager transactionManager
    ) {
        this(
                connectedRepositoryService,
                userRepository,
                conversationRepository,
                conversationMessageRepository,
                conversationPromptBuilder,
                embeddingService,
                ragQueryService,
                ragContextBuilder,
                ollamaChatClient,
                ragProperties,
                buildReadTransaction(transactionManager),
                buildWriteTransaction(transactionManager)
        );
    }

    ConversationService(
            ConnectedRepositoryService connectedRepositoryService,
            UserRepository userRepository,
            ConversationRepository conversationRepository,
            ConversationMessageRepository conversationMessageRepository,
            ConversationPromptBuilder conversationPromptBuilder,
            EmbeddingService embeddingService,
            RagQueryService ragQueryService,
            RagContextBuilder ragContextBuilder,
            OllamaChatClient ollamaChatClient,
            RagProperties ragProperties,
            TransactionOperations readTransaction,
            TransactionOperations writeTransaction
    ) {
        this.connectedRepositoryService = connectedRepositoryService;
        this.userRepository = userRepository;
        this.conversationRepository = conversationRepository;
        this.conversationMessageRepository = conversationMessageRepository;
        this.conversationPromptBuilder = conversationPromptBuilder;
        this.embeddingService = embeddingService;
        this.ragQueryService = ragQueryService;
        this.ragContextBuilder = ragContextBuilder;
        this.ollamaChatClient = ollamaChatClient;
        this.ragProperties = ragProperties;
        this.readTransaction = readTransaction;
        this.writeTransaction = writeTransaction;
        this.objectMapper = JsonMapper.builder().build();
    }

    /**
     * Creates a new conversation scoped strictly to the authenticated user and owned repository.
     */
    public ConversationSummaryResponse createConversation(
            Long userId,
            Long repositoryId,
            CreateConversationRequest request
    ) {
        return writeTransaction.execute(status -> {
            ConnectedRepository repository = connectedRepositoryService.findOwnedRepository(userId, repositoryId);
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Authenticated user record not found."));

            String rawTitle = request != null ? request.title() : null;
            String title = (rawTitle == null || rawTitle.isBlank())
                    ? DEFAULT_CONVERSATION_TITLE
                    : normalizeTitle(rawTitle);

            Conversation saved = conversationRepository.save(Conversation.builder()
                    .user(user)
                    .connectedRepository(repository)
                    .title(title)
                    .build());

            return toSummary(saved, repository.getFullName(), 0L);
        });
    }

    /**
     * Lists conversations owned by the authenticated user for the owned repository, ordered by recency.
     */
    public List<ConversationSummaryResponse> listConversations(Long userId, Long repositoryId) {
        return readTransaction.execute(status -> {
            ConnectedRepository repository = connectedRepositoryService.findOwnedRepository(userId, repositoryId);
            List<Conversation> conversations = conversationRepository
                    .findAllByUserIdAndConnectedRepositoryIdOrderByUpdatedAtDescIdDesc(userId, repository.getId());

            List<ConversationSummaryResponse> summaries = new ArrayList<>(conversations.size());
            for (Conversation conversation : conversations) {
                long count = conversationMessageRepository.countByConversationId(conversation.getId());
                summaries.add(toSummary(conversation, repository.getFullName(), count));
            }
            return summaries;
        });
    }

    /**
     * Retrieves one owned conversation and its persisted messages ordered by ascending sequence number.
     */
    public ConversationDetailResponse getConversation(Long userId, Long repositoryId, Long conversationId) {
        return readTransaction.execute(status -> {
            ConnectedRepository repository = connectedRepositoryService.findOwnedRepository(userId, repositoryId);
            Conversation conversation = conversationRepository
                    .findByIdAndUserIdAndConnectedRepositoryId(conversationId, userId, repository.getId())
                    .orElseThrow(() -> conversationNotFound(conversationId));

            List<ConversationMessage> messages = conversationMessageRepository
                    .findAllByConversationIdAndConversationUserIdAndConversationConnectedRepositoryIdOrderBySequenceNumberAsc(
                            conversation.getId(),
                            userId,
                            repository.getId()
                    );

            List<ConversationMessageResponse> messageResponses = messages.stream()
                    .map(this::toMessageResponse)
                    .toList();

            return new ConversationDetailResponse(
                    conversation.getId(),
                    repository.getId(),
                    repository.getFullName(),
                    conversation.getTitle(),
                    conversation.getCreatedAt(),
                    conversation.getUpdatedAt(),
                    messageResponses
            );
        });
    }

    /**
     * Deletes a single owned conversation and its messages.
     */
    public void deleteConversation(Long userId, Long repositoryId, Long conversationId) {
        writeTransaction.executeWithoutResult(status -> {
            ConnectedRepository repository = connectedRepositoryService.findOwnedRepository(userId, repositoryId);
            Conversation conversation = conversationRepository
                    .findByIdAndUserIdAndConnectedRepositoryId(conversationId, userId, repository.getId())
                    .orElseThrow(() -> conversationNotFound(conversationId));
            conversationRepository.delete(conversation);
        });
    }

    /**
     * Executes a conversation-aware RAG turn:
     * validates ownership & indexing readiness, embeds enriched query and generates reply outside DB transactions,
     * then atomically persists both USER and ASSISTANT messages under a short pessimistic row lock.
     */
    public SendConversationMessageResponse sendMessage(
            Long userId,
            Long repositoryId,
            Long conversationId,
            AskRepositoryRequest request
    ) {
        String question = ragQueryService.validateQuestion(request);
        int topK = ragQueryService.resolveTopK(request);

        ConversationReadSnapshot snapshot = readTransaction.execute(status -> {
            ConnectedRepository repository = connectedRepositoryService.findOwnedRepository(userId, repositoryId);
            ragQueryService.verifyRepositoryReadyForRag(repository);

            Conversation conversation = conversationRepository
                    .findByIdAndUserIdAndConnectedRepositoryId(conversationId, userId, repository.getId())
                    .orElseThrow(() -> conversationNotFound(conversationId));

            List<ConversationMessage> history = conversationMessageRepository
                    .findAllByConversationIdAndConversationUserIdAndConversationConnectedRepositoryIdOrderBySequenceNumberAsc(
                            conversation.getId(),
                            userId,
                            repository.getId()
                    );

            List<RagSourceReference> previousSources = extractLatestAssistantSources(history);
            return new ConversationReadSnapshot(
                    conversation.getId(),
                    repository.getId(),
                    repository.getFullName(),
                    List.copyOf(history),
                    previousSources
            );
        });

        List<ConversationPromptBuilder.PromptHistoryMessage> boundedHistory =
                conversationPromptBuilder.buildBoundedHistory(snapshot.history(), question);
        String retrievalQuery = conversationPromptBuilder.buildRetrievalQuery(
                question,
                snapshot.history(),
                snapshot.previousSources()
        );

        float[] queryEmbedding = embeddingService.embedQuery(retrievalQuery);
        List<RetrievedChunk> relevant = ragQueryService.retrieveRelevantChunks(
                snapshot.repositoryId(),
                userId,
                queryEmbedding,
                topK
        );

        String systemPrompt = conversationPromptBuilder.groundedMultiTurnSystemPrompt();
        int remainingCodeChars = conversationPromptBuilder.calculateRemainingCodeContextChars(
                systemPrompt,
                boundedHistory,
                question
        );
        RagContextBuilder.BuiltRagContext builtContext = ragContextBuilder.buildContext(relevant, remainingCodeChars);

        String answer;
        boolean sufficientContext;
        List<RagSourceReference> sources;

        if (relevant.isEmpty() || builtContext.isEmpty()) {
            answer = RagQueryService.INSUFFICIENT_CONTEXT_MESSAGE;
            sufficientContext = false;
            sources = List.of();
        } else {
            List<ChatMessage> messages = buildMultiTurnMessages(
                    systemPrompt,
                    boundedHistory,
                    snapshot.repositoryFullName(),
                    question,
                    builtContext.context()
            );
            answer = ollamaChatClient.generateAnswer(messages);
            sufficientContext = true;
            sources = builtContext.sources();
        }

        String serializedSources = serializeSources(sources);
        String chatModel = ragProperties.getChatModel();

        PersistedTurnResult persisted = writeTransaction.execute(status -> {
            Conversation lockedConversation = conversationRepository
                    .findOwnedForUpdate(snapshot.conversationId(), userId, snapshot.repositoryId())
                    .orElseThrow(() -> conversationNotFound(snapshot.conversationId()));

            int nextSequence = conversationMessageRepository
                    .findMaxSequenceNumberByConversationId(lockedConversation.getId()) + 1;

            ConversationMessage userMessage = conversationMessageRepository.save(ConversationMessage.builder()
                    .conversation(lockedConversation)
                    .sequenceNumber(nextSequence)
                    .role(MessageRole.USER)
                    .content(question)
                    .retrievalQuery(retrievalQuery)
                    .build());

            ConversationMessage assistantMessage = conversationMessageRepository.save(ConversationMessage.builder()
                    .conversation(lockedConversation)
                    .sequenceNumber(nextSequence + 1)
                    .role(MessageRole.ASSISTANT)
                    .content(answer)
                    .sufficientContext(sufficientContext)
                    .model(chatModel)
                    .sourcesJson(serializedSources)
                    .build());

            if (nextSequence == 1 && DEFAULT_CONVERSATION_TITLE.equals(lockedConversation.getTitle())) {
                lockedConversation.setTitle(normalizeTitle(question));
            }
            lockedConversation.setUpdatedAt(Instant.now());
            conversationRepository.save(lockedConversation);

            return new PersistedTurnResult(
                    userMessage.getId(),
                    assistantMessage.getId(),
                    userMessage.getSequenceNumber(),
                    assistantMessage.getSequenceNumber()
            );
        });

        return new SendConversationMessageResponse(
                snapshot.conversationId(),
                snapshot.repositoryId(),
                snapshot.repositoryFullName(),
                persisted.userMessageId(),
                persisted.assistantMessageId(),
                persisted.userSequenceNumber(),
                persisted.assistantSequenceNumber(),
                question,
                answer,
                sufficientContext,
                chatModel,
                sources
        );
    }

    private List<ChatMessage> buildMultiTurnMessages(
            String systemPrompt,
            List<ConversationPromptBuilder.PromptHistoryMessage> boundedHistory,
            String repositoryFullName,
            String question,
            String context
    ) {
        List<ChatMessage> messages = new ArrayList<>(boundedHistory.size() + 2);
        messages.add(ChatMessage.system(systemPrompt));
        for (ConversationPromptBuilder.PromptHistoryMessage turnMessage : boundedHistory) {
            if (turnMessage.role() == MessageRole.USER) {
                messages.add(ChatMessage.user(turnMessage.content()));
            } else if (turnMessage.role() == MessageRole.ASSISTANT) {
                messages.add(ChatMessage.assistant(turnMessage.content()));
            }
        }
        messages.add(ChatMessage.user(ragQueryService.buildUserPrompt(repositoryFullName, question, context)));
        return List.copyOf(messages);
    }

    private List<RagSourceReference> extractLatestAssistantSources(List<ConversationMessage> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationMessage message = history.get(i);
            if (message.getRole() == MessageRole.ASSISTANT
                    && message.getSourcesJson() != null
                    && !message.getSourcesJson().isBlank()) {
                List<RagSourceReference> parsed = deserializeSources(message.getSourcesJson());
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            }
        }
        return List.of();
    }

    private String serializeSources(List<RagSourceReference> sources) {
        if (sources == null || sources.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(sources);
        } catch (Exception ex) {
            log.warn("Failed to serialize conversation source references: {}", ex.getMessage());
            return "[]";
        }
    }

    private List<RagSourceReference> deserializeSources(String sourcesJson) {
        if (sourcesJson == null || sourcesJson.isBlank()) {
            return List.of();
        }
        try {
            List<RagSourceReference> parsed = objectMapper.readValue(sourcesJson, SOURCE_LIST_TYPE);
            return parsed != null ? List.copyOf(parsed) : List.of();
        } catch (Exception ex) {
            log.warn("Failed to deserialize persisted conversation sources: {}", ex.getMessage());
            return List.of();
        }
    }

    private ConversationSummaryResponse toSummary(Conversation conversation, String fullName, long messageCount) {
        return new ConversationSummaryResponse(
                conversation.getId(),
                conversation.getConnectedRepository().getId(),
                fullName,
                conversation.getTitle(),
                messageCount,
                conversation.getCreatedAt(),
                conversation.getUpdatedAt()
        );
    }

    private ConversationMessageResponse toMessageResponse(ConversationMessage message) {
        return new ConversationMessageResponse(
                message.getId(),
                message.getSequenceNumber(),
                message.getRole(),
                message.getContent(),
                message.getSufficientContext(),
                message.getModel(),
                deserializeSources(message.getSourcesJson()),
                message.getCreatedAt()
        );
    }

    static String normalizeTitle(String rawText) {
        String collapsed = rawText.trim().replaceAll("\\s+", " ");
        if (collapsed.length() <= MAX_TITLE_LENGTH) {
            return collapsed;
        }
        String slice = collapsed.substring(0, MAX_TITLE_LENGTH);
        int lastSpace = slice.lastIndexOf(' ');
        if (lastSpace >= MAX_TITLE_LENGTH / 2) {
            slice = slice.substring(0, lastSpace);
        }
        return slice.trim();
    }

    private ResourceNotFoundException conversationNotFound(Long conversationId) {
        return new ResourceNotFoundException("Conversation with id " + conversationId + " was not found.");
    }

    private static TransactionOperations buildReadTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template;
    }

    private static TransactionOperations buildWriteTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(false);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template;
    }

    private record ConversationReadSnapshot(
            Long conversationId,
            Long repositoryId,
            String repositoryFullName,
            List<ConversationMessage> history,
            List<RagSourceReference> previousSources
    ) {
    }

    private record PersistedTurnResult(
            Long userMessageId,
            Long assistantMessageId,
            int userSequenceNumber,
            int assistantSequenceNumber
    ) {
    }
}
