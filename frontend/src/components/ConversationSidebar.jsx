function formatUpdatedAt(isoString) {
  if (!isoString) return 'Just now';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return 'Unknown';
  return date.toLocaleString(undefined, {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export default function ConversationSidebar({
  conversations,
  activeConversationId,
  loadingList,
  creating,
  deletingId,
  sending,
  onSelectConversation,
  onDeleteConversation,
  onNewConversation,
}) {
  const busy = creating || sending;

  return (
    <aside className="chat-sidebar" aria-label="Repository conversation history">
      <div className="chat-sidebar-header">
        <span className="chat-sidebar-title">Conversations</span>
        <button
          type="button"
          className="btn btn-primary btn-sm"
          onClick={onNewConversation}
          disabled={busy || deletingId !== null}
        >
          {creating ? 'Creating...' : 'New Conversation'}
        </button>
      </div>

      <div className="chat-sidebar-list">
        {loadingList ? (
          <div className="chat-empty-note muted">Loading conversations...</div>
        ) : conversations.length === 0 ? (
          <div className="chat-empty-note muted">
            No previous conversations for this repository yet. Click{' '}
            <strong>New Conversation</strong> to start one.
          </div>
        ) : (
          conversations.map((conv) => {
            const isActive = conv.id === activeConversationId;
            const isDeleting = deletingId === conv.id;
            const count = conv.messageCount ?? 0;

            return (
              <div
                key={conv.id}
                className={`conversation-row ${isActive ? 'conversation-row-active' : ''}`}
              >
                <button
                  type="button"
                  className="conversation-select-btn"
                  onClick={() => onSelectConversation(conv.id)}
                  disabled={busy || isDeleting}
                >
                  <span className="conversation-title">{conv.title || 'New conversation'}</span>
                  <span className="conversation-meta">
                    {count} {count === 1 ? 'message' : 'messages'} •{' '}
                    {formatUpdatedAt(conv.updatedAt || conv.createdAt)}
                  </span>
                </button>

                <button
                  type="button"
                  className="btn btn-danger-outline conversation-delete-btn"
                  onClick={() => onDeleteConversation(conv)}
                  disabled={busy || deletingId !== null}
                  aria-label={`Delete conversation ${conv.title || conv.id}`}
                  title="Delete conversation"
                >
                  {isDeleting ? '...' : 'Delete'}
                </button>
              </div>
            );
          })
        )}
      </div>
    </aside>
  );
}
