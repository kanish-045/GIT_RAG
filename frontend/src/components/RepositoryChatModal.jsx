import { useCallback, useEffect, useRef, useState } from 'react';
import {
  createConversation,
  deleteConversation,
  fetchConversationDetail,
  fetchConversations,
  sendConversationMessage,
  UnauthorizedError,
} from '../api/client';
import ChatMessageList from './ChatMessageList';
import ConversationSidebar from './ConversationSidebar';

const MAX_QUESTION_CHARS = 2000;

function getIndexingDisabledReason(status) {
  switch (status) {
    case 'INDEXING':
      return 'Repository indexing is currently running. You can browse existing conversations now, and message sending will re-enable once indexing finishes.';
    case 'FAILED':
      return 'The last repository indexing job failed. Retry indexing from the workspace before asking new questions.';
    case 'NOT_INDEXED':
    default:
      return 'This repository has not been indexed yet. Run Index Repository from the workspace before sending questions.';
  }
}

function getStatusBadgeClass(status) {
  switch (status) {
    case 'INDEXED':
      return 'status-indexed';
    case 'INDEXING':
      return 'status-indexing';
    case 'FAILED':
      return 'status-failed';
    default:
      return 'status-not-indexed';
  }
}

function toUserFriendlyError(err, fallback) {
  const message = err?.message || '';
  if (!message) return fallback;
  if (message === 'Failed to fetch') {
    return 'Unable to connect to the backend server. Please verify it is running and try again.';
  }
  return message;
}

export default function RepositoryChatModal({
  repo,
  activeConversationId,
  onSelectConversation,
  onClearConversation,
  onClose,
  onSessionExpired,
}) {
  const [conversations, setConversations] = useState([]);
  const [activeConversation, setActiveConversation] = useState(null);
  const [draft, setDraft] = useState('');
  const [loadingList, setLoadingList] = useState(true);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [creating, setCreating] = useState(false);
  const [deletingId, setDeletingId] = useState(null);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState('');

  const mountedRef = useRef(true);
  const listRequestSeqRef = useRef(0);
  const detailRequestSeqRef = useRef(0);
  const skipNextDetailFetchIdRef = useRef(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    const handleKeyDown = (event) => {
      if (event.key === 'Escape' && !sending) {
        onClose();
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => {
      window.removeEventListener('keydown', handleKeyDown);
    };
  }, [onClose, sending]);

  const refreshConversations = useCallback(
    async ({ showSpinner = false } = {}) => {
      const reqSeq = ++listRequestSeqRef.current;
      if (showSpinner) {
        setLoadingList(true);
      }
      try {
        const list = await fetchConversations(repo.id);
        if (!mountedRef.current || reqSeq !== listRequestSeqRef.current) return;
        setConversations(Array.isArray(list) ? list : []);
      } catch (err) {
        if (!mountedRef.current || reqSeq !== listRequestSeqRef.current) return;
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
          return;
        }
        setError(toUserFriendlyError(err, 'Failed to load conversations.'));
      } finally {
        if (mountedRef.current && reqSeq === listRequestSeqRef.current) {
          setLoadingList(false);
        }
      }
    },
    [repo.id, onSessionExpired]
  );

  useEffect(() => {
    setConversations([]);
    setActiveConversation(null);
    setDraft('');
    setError('');
    skipNextDetailFetchIdRef.current = null;
    refreshConversations({ showSpinner: true });
  }, [repo.id, refreshConversations]);

  useEffect(() => {
    if (!activeConversationId) {
      detailRequestSeqRef.current += 1;
      setActiveConversation(null);
      setLoadingDetail(false);
      return;
    }

    if (skipNextDetailFetchIdRef.current === activeConversationId) {
      skipNextDetailFetchIdRef.current = null;
      return;
    }

    const reqSeq = ++detailRequestSeqRef.current;
    setLoadingDetail(true);
    setError('');

    fetchConversationDetail(repo.id, activeConversationId)
      .then((detail) => {
        if (!mountedRef.current || reqSeq !== detailRequestSeqRef.current) return;
        setActiveConversation(detail);
      })
      .catch((err) => {
        if (!mountedRef.current || reqSeq !== detailRequestSeqRef.current) return;
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
          return;
        }
        setActiveConversation(null);
        onClearConversation({ replace: true });
        setError(
          toUserFriendlyError(
            err,
            'The selected conversation could not be loaded for this repository.'
          )
        );
      })
      .finally(() => {
        if (mountedRef.current && reqSeq === detailRequestSeqRef.current) {
          setLoadingDetail(false);
        }
      });
  }, [repo.id, activeConversationId, onClearConversation, onSessionExpired]);

  const handleNewConversation = async () => {
    if (creating || sending) return;
    setCreating(true);
    setError('');
    try {
      const created = await createConversation(repo.id);
      if (!mountedRef.current) return;

      skipNextDetailFetchIdRef.current = created.id;
      setActiveConversation({ ...created, messages: [] });
      onSelectConversation(created.id);
      await refreshConversations();
    } catch (err) {
      if (!mountedRef.current) return;
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(toUserFriendlyError(err, 'Could not create a new conversation.'));
    } finally {
      if (mountedRef.current) {
        setCreating(false);
      }
    }
  };

  const handleSelectConversation = (conversationId) => {
    if (sending || creating || conversationId === activeConversationId) {
      return;
    }
    setError('');
    onSelectConversation(conversationId);
  };

  const handleDeleteConversation = async (conv) => {
    if (sending || creating || deletingId !== null) return;
    const label = conv.title || `Conversation #${conv.id}`;
    if (!window.confirm(`Delete "${label}"? This will remove all messages in this conversation.`)) {
      return;
    }

    setDeletingId(conv.id);
    setError('');
    try {
      await deleteConversation(repo.id, conv.id);
      if (!mountedRef.current) return;

      if (activeConversationId === conv.id) {
        setActiveConversation(null);
        onClearConversation({ replace: true });
      }
      await refreshConversations();
    } catch (err) {
      if (!mountedRef.current) return;
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(toUserFriendlyError(err, 'Failed to delete conversation.'));
    } finally {
      if (mountedRef.current) {
        setDeletingId(null);
      }
    }
  };

  const handleSendMessage = async (event) => {
    event.preventDefault();
    if (sending || creating || !activeConversationId) return;

    if (repo.indexingStatus !== 'INDEXED') {
      setError(getIndexingDisabledReason(repo.indexingStatus));
      return;
    }

    const trimmed = draft.trim();
    if (!trimmed) {
      setError('Please enter a question before sending.');
      return;
    }
    if (trimmed.length > MAX_QUESTION_CHARS) {
      setError(`Question must not exceed ${MAX_QUESTION_CHARS} characters.`);
      return;
    }

    setSending(true);
    setError('');
    try {
      const turn = await sendConversationMessage(repo.id, activeConversationId, trimmed);
      if (!mountedRef.current) return;

      const nowIso = new Date().toISOString();
      const confirmedUserMsg = {
        id: turn.userMessageId,
        sequenceNumber: turn.userSequenceNumber,
        role: 'USER',
        content: turn.question,
        sufficientContext: null,
        model: null,
        sources: [],
        createdAt: nowIso,
      };
      const confirmedAssistantMsg = {
        id: turn.assistantMessageId,
        sequenceNumber: turn.assistantSequenceNumber,
        role: 'ASSISTANT',
        content: turn.answer,
        sufficientContext: turn.sufficientContext,
        model: turn.model,
        sources: Array.isArray(turn.sources) ? turn.sources : [],
        createdAt: nowIso,
      };

      setActiveConversation((prev) => {
        if (!prev || prev.id !== turn.conversationId) {
          return prev;
        }
        const existingMessages = Array.isArray(prev.messages) ? prev.messages : [];
        const updatedTitle =
          prev.title === 'New conversation' && turn.userSequenceNumber === 1
            ? turn.question.slice(0, 200)
            : prev.title;
        return {
          ...prev,
          title: updatedTitle,
          messages: [...existingMessages, confirmedUserMsg, confirmedAssistantMsg],
        };
      });
      setDraft('');
      await refreshConversations();
    } catch (err) {
      if (!mountedRef.current) return;
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      // Draft is intentionally kept untouched so the user can retry after 409/503/504 errors.
      setError(toUserFriendlyError(err, 'Unable to generate an answer. Please retry.'));
    } finally {
      if (mountedRef.current) {
        setSending(false);
      }
    }
  };

  const handleComposerKeyDown = (event) => {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      handleSendMessage(event);
    }
  };

  const isIndexed = repo.indexingStatus === 'INDEXED';
  const trimmedLength = draft.trim().length;
  const overLimit = trimmedLength > MAX_QUESTION_CHARS;
  const canSubmit =
    Boolean(activeConversationId) && isIndexed && !sending && !loadingDetail && trimmedLength > 0 && !overLimit;

  return (
    <div
      className="modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label={`Chat with ${repo.fullName}`}
    >
      <div className="modal-panel chat-modal-panel">
        <header className="modal-header chat-modal-header">
          <div className="chat-header-title-group">
            <div className="chat-header-title-row">
              <h3>{repo.fullName} — Repository Chat</h3>
              <span className={`pill ${getStatusBadgeClass(repo.indexingStatus)}`}>
                {repo.indexingStatus}
              </span>
            </div>
            <p className="muted">
              Ask grounded questions using indexed chunks and conversation history
              {repo.lastIndexedCommitSha ? ` • Commit ${repo.lastIndexedCommitSha.slice(0, 7)}` : ''}
            </p>
          </div>

          <div className="chat-header-actions">
            {activeConversationId && (
              <button
                type="button"
                className="btn btn-secondary btn-sm"
                onClick={() => onClearConversation({ replace: false })}
                disabled={sending}
              >
                All Conversations
              </button>
            )}
            <button
              type="button"
              className="btn btn-primary btn-sm"
              onClick={handleNewConversation}
              disabled={creating || sending}
            >
              {creating ? 'Creating...' : 'New Conversation'}
            </button>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={onClose}
              disabled={sending}
            >
              Close Chat
            </button>
          </div>
        </header>

        {error && (
          <div className="alert alert-error chat-alert" role="alert">
            {error}
          </div>
        )}

        {!isIndexed && (
          <div className="chat-status-warning" role="status">
            {getIndexingDisabledReason(repo.indexingStatus)}
          </div>
        )}

        <div className="chat-split">
          <ConversationSidebar
            conversations={conversations}
            activeConversationId={activeConversationId}
            loadingList={loadingList}
            creating={creating}
            deletingId={deletingId}
            sending={sending}
            onSelectConversation={handleSelectConversation}
            onDeleteConversation={handleDeleteConversation}
            onNewConversation={handleNewConversation}
          />

          <section className="chat-main-panel" aria-label="Active conversation">
            <ChatMessageList
              repo={repo}
              activeConversation={activeConversation}
              activeConversationId={activeConversationId}
              loadingDetail={loadingDetail}
              sending={sending}
              creating={creating}
              onNewConversation={handleNewConversation}
            />

            <form className="chat-composer" onSubmit={handleSendMessage}>
              <textarea
                className="chat-input"
                rows={3}
                placeholder={
                  !activeConversationId
                    ? 'Select or create a conversation to start asking questions...'
                    : !isIndexed
                      ? 'Message sending is disabled until repository indexing completes...'
                      : 'Ask a question or follow up on the previous answer... (Enter to send, Shift+Enter for new line)'
                }
                value={draft}
                onChange={(e) => setDraft(e.target.value)}
                onKeyDown={handleComposerKeyDown}
                disabled={!activeConversationId || !isIndexed || sending || loadingDetail}
                maxLength={MAX_QUESTION_CHARS + 200}
                aria-label="Conversation question input"
              />
              <div className="chat-composer-footer">
                <span className={`chat-char-count ${overLimit ? 'chat-char-count-over' : ''}`}>
                  {trimmedLength} / {MAX_QUESTION_CHARS}
                </span>
                <button
                  type="submit"
                  className="btn btn-primary btn-sm"
                  disabled={!canSubmit}
                >
                  {sending ? 'Generating...' : 'Send'}
                </button>
              </div>
            </form>
          </section>
        </div>
      </div>
    </div>
  );
}
