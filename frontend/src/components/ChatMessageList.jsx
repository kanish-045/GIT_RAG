import { useEffect, useRef } from 'react';

function formatMessageTime(isoString) {
  if (!isoString) return '';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleTimeString(undefined, {
    hour: '2-digit',
    minute: '2-digit',
  });
}

function formatSimilarity(similarity) {
  if (typeof similarity !== 'number' || !Number.isFinite(similarity)) {
    return null;
  }
  return `${Math.round(similarity * 100)}% match`;
}

export default function ChatMessageList({
  repo,
  activeConversation,
  activeConversationId,
  loadingDetail,
  sending,
  creating,
  onNewConversation,
}) {
  const bottomRef = useRef(null);
  const messageCount = activeConversation?.messages?.length ?? 0;

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [activeConversationId, messageCount, sending]);

  if (!activeConversationId) {
    return (
      <div className="chat-feed chat-feed-empty">
        <div className="chat-empty-state">
          <h4>Start a Conversation</h4>
          <p className="muted">
            Select an existing conversation on the left or start a new one to ask grounded questions
            about <strong>{repo.fullName}</strong>.
          </p>
          <button
            type="button"
            className="btn btn-primary btn-sm"
            onClick={onNewConversation}
            disabled={creating || sending}
          >
            {creating ? 'Creating...' : 'New Conversation'}
          </button>
        </div>
      </div>
    );
  }

  if (loadingDetail) {
    return (
      <div className="chat-feed chat-feed-empty">
        <div className="muted">Loading conversation messages...</div>
      </div>
    );
  }

  if (!activeConversation) {
    return (
      <div className="chat-feed chat-feed-empty">
        <div className="muted">Select a conversation to view its messages.</div>
      </div>
    );
  }

  const messages = activeConversation.messages || [];

  return (
    <div className="chat-feed" aria-label="Conversation messages">
      {messages.length === 0 && !sending ? (
        <div className="chat-empty-state">
          <h4>{activeConversation.title || 'New conversation'}</h4>
          <p className="muted">
            Ask a question below to search indexed chunks from <strong>{repo.fullName}</strong>.
          </p>
        </div>
      ) : (
        messages.map((message) => {
          const isUser = message.role === 'USER';
          const timeLabel = formatMessageTime(message.createdAt);
          const sources = Array.isArray(message.sources) ? message.sources : [];
          const hasInsufficientContext = !isUser && message.sufficientContext === false;

          return (
            <article
              key={message.id ?? `${message.role}-${message.sequenceNumber}`}
              className={`chat-message ${isUser ? 'chat-message-user' : 'chat-message-assistant'}`}
            >
              <header className="chat-message-header">
                <span className="chat-message-author">{isUser ? 'You' : 'Assistant'}</span>
                <div className="chat-message-badges">
                  {!isUser && message.model && (
                    <span className="pill pill-public">{message.model}</span>
                  )}
                  {timeLabel && <span className="chat-message-time">{timeLabel}</span>}
                </div>
              </header>

              {hasInsufficientContext && (
                <div className="chat-insufficient-banner" role="note">
                  Insufficient repository context — indexed code snippets did not contain enough
                  evidence for a verified answer.
                </div>
              )}

              <div className="chat-message-body">{message.content}</div>

              {!isUser && sources.length > 0 && (
                <section className="chat-sources" aria-label="Retrieved code sources">
                  <div className="chat-sources-heading">Sources ({sources.length})</div>
                  <ul className="chat-sources-list">
                    {sources.map((src, index) => {
                      const simText = formatSimilarity(src.similarity);
                      const lineRange =
                        src.startLine != null && src.endLine != null
                          ? `L${src.startLine}-${src.endLine}`
                          : src.startLine != null
                            ? `L${src.startLine}`
                            : null;

                      return (
                        <li
                          key={`${src.chunkId ?? 'src'}-${src.sourceIndex ?? index}`}
                          className="chat-source-item"
                        >
                          <span className="chat-source-index">
                            [SOURCE {src.sourceIndex ?? index + 1}]
                          </span>
                          <code className="chat-source-path">
                            {src.filePath || 'Unknown file'}
                            {lineRange ? `:${lineRange}` : ''}
                          </code>
                          {src.language && (
                            <span className="pill pill-public">{src.language}</span>
                          )}
                          {simText && <span className="chat-source-similarity">{simText}</span>}
                        </li>
                      );
                    })}
                  </ul>
                </section>
              )}
            </article>
          );
        })
      )}

      {sending && (
        <article className="chat-message chat-message-assistant chat-message-generating">
          <header className="chat-message-header">
            <span className="chat-message-author">Assistant</span>
          </header>
          <div className="chat-message-body muted">
            Retrieving relevant repository code and generating answer...
          </div>
        </article>
      )}

      <div ref={bottomRef} />
    </div>
  );
}
