import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  connectRepositories,
  disconnectRepository,
  fetchConnectedRepositories,
  fetchIndexingStatus,
  fetchRepositories,
  logoutUser,
  startRepositoryIndexing,
  UnauthorizedError,
} from '../api/client';
import IndexedFilesModal from './IndexedFilesModal';
import RepositoryChatModal from './RepositoryChatModal';

function formatDate(isoString) {
  if (!isoString) return 'Unknown';
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) return 'Unknown';
  return date.toLocaleDateString(undefined, {
    year: 'numeric',
    month: 'short',
    day: 'numeric',
  });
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

function getIndexButtonLabel(status) {
  switch (status) {
    case 'INDEXING':
      return 'Indexing...';
    case 'INDEXED':
      return 'Re-index';
    case 'FAILED':
      return 'Retry Indexing';
    default:
      return 'Index Repository';
  }
}

function parsePositiveParam(params, key) {
  const raw = params.get(key);
  if (!raw || !/^\d+$/.test(raw.trim())) {
    return null;
  }
  const parsed = Number(raw.trim());
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

function readChatUrlState() {
  const params = new URLSearchParams(window.location.search);
  return {
    rawRepoId: params.get('repoId'),
    rawConversationId: params.get('conversationId'),
    repoId: parsePositiveParam(params, 'repoId'),
    conversationId: parsePositiveParam(params, 'conversationId'),
  };
}

function writeChatUrlState(repoId, conversationId = null, { replace = false } = {}) {
  const url = new URL(window.location.href);
  if (repoId) {
    url.searchParams.set('repoId', String(repoId));
    if (conversationId) {
      url.searchParams.set('conversationId', String(conversationId));
    } else {
      url.searchParams.delete('conversationId');
    }
  } else {
    url.searchParams.delete('repoId');
    url.searchParams.delete('conversationId');
  }

  const nextUrl = `${url.pathname}${url.search}${url.hash}`;
  const currentUrl = `${window.location.pathname}${window.location.search}${window.location.hash}`;
  if (nextUrl === currentUrl) {
    return;
  }
  if (replace) {
    window.history.replaceState({}, '', nextUrl);
  } else {
    window.history.pushState({}, '', nextUrl);
  }
}

export default function DashboardPage({ user, onLoggedOut, onSessionExpired }) {
  const [repoData, setRepoData] = useState({
    repositories: [],
    page: 1,
    perPage: 12,
    hasNext: false,
    hasPrevious: false,
    nextPage: null,
    previousPage: null,
    lastPage: null,
  });
  const [connectedRepos, setConnectedRepos] = useState([]);
  const [connectedLoaded, setConnectedLoaded] = useState(false);
  const [chatUrlState, setChatUrlState] = useState(() => readChatUrlState());
  const [progressByRepoId, setProgressByRepoId] = useState({});
  const [selectedRepoIds, setSelectedRepoIds] = useState(() => new Set());
  const [viewingFilesRepo, setViewingFilesRepo] = useState(null);
  const [page, setPage] = useState(1);
  const [perPage, setPerPage] = useState(12);
  const [searchQuery, setSearchQuery] = useState('');
  const [loadingRepos, setLoadingRepos] = useState(true);
  const [loadingConnected, setLoadingConnected] = useState(true);
  const [savingSelection, setSavingSelection] = useState(false);
  const [startingIndexId, setStartingIndexId] = useState(null);
  const [removingId, setRemovingId] = useState(null);
  const [loggingOut, setLoggingOut] = useState(false);
  const [error, setError] = useState('');
  const [successMessage, setSuccessMessage] = useState('');

  const loadRepositories = useCallback(
    async (targetPage, targetPerPage) => {
      setLoadingRepos(true);
      setError('');
      try {
        const data = await fetchRepositories(targetPage, targetPerPage);
        setRepoData(data);
      } catch (err) {
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
          return;
        }
        setError(err.message || 'Could not load repositories.');
      } finally {
        setLoadingRepos(false);
      }
    },
    [onSessionExpired]
  );

  const loadConnectedRepositories = useCallback(async () => {
    setLoadingConnected(true);
    try {
      const items = await fetchConnectedRepositories();
      setConnectedRepos(items);
      setConnectedLoaded(true);
    } catch (err) {
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(err.message || 'Could not load connected repositories.');
    } finally {
      setLoadingConnected(false);
    }
  }, [onSessionExpired]);

  useEffect(() => {
    const handlePopState = () => {
      setChatUrlState(readChatUrlState());
    };
    window.addEventListener('popstate', handlePopState);
    return () => {
      window.removeEventListener('popstate', handlePopState);
    };
  }, []);

  const chattingRepo = useMemo(() => {
    if (!chatUrlState.repoId) {
      return null;
    }
    return connectedRepos.find((repo) => repo.id === chatUrlState.repoId) || null;
  }, [connectedRepos, chatUrlState.repoId]);

  useEffect(() => {
    if (!connectedLoaded) {
      return;
    }

    const hasRepoParam = chatUrlState.rawRepoId !== null;
    const hasConversationParam = chatUrlState.rawConversationId !== null;

    if (hasRepoParam && !chattingRepo) {
      writeChatUrlState(null, null, { replace: true });
      setChatUrlState({
        rawRepoId: null,
        rawConversationId: null,
        repoId: null,
        conversationId: null,
      });
      return;
    }

    if (!chattingRepo && hasConversationParam) {
      writeChatUrlState(null, null, { replace: true });
      setChatUrlState({
        rawRepoId: null,
        rawConversationId: null,
        repoId: null,
        conversationId: null,
      });
      return;
    }

    if (chattingRepo && hasConversationParam && !chatUrlState.conversationId) {
      writeChatUrlState(chattingRepo.id, null, { replace: true });
      setChatUrlState((prev) => ({
        ...prev,
        rawConversationId: null,
        conversationId: null,
      }));
    }
  }, [connectedLoaded, chattingRepo, chatUrlState]);

  useEffect(() => {
    loadRepositories(page, perPage);
  }, [page, perPage, loadRepositories]);

  useEffect(() => {
    loadConnectedRepositories();
  }, [loadConnectedRepositories]);

  const activeIndexingIds = useMemo(
    () => connectedRepos.filter((r) => r.indexingStatus === 'INDEXING').map((r) => r.id),
    [connectedRepos]
  );

  useEffect(() => {
    if (activeIndexingIds.length === 0) {
      return undefined;
    }

    let cancelled = false;
    const pollStatuses = async () => {
      try {
        const statuses = await Promise.all(
          activeIndexingIds.map((id) => fetchIndexingStatus(id))
        );
        if (cancelled) return;

        let anyFinished = false;
        setProgressByRepoId((prev) => {
          const next = { ...prev };
          for (const st of statuses) {
            next[st.connectedRepositoryId] = st;
            if (st.indexingStatus !== 'INDEXING') {
              anyFinished = true;
            }
          }
          return next;
        });

        if (anyFinished) {
          await loadConnectedRepositories();
        }
      } catch (err) {
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
        }
      }
    };

    pollStatuses();
    const intervalId = setInterval(pollStatuses, 1500);
    return () => {
      cancelled = true;
      clearInterval(intervalId);
    };
  }, [activeIndexingIds, loadConnectedRepositories, onSessionExpired]);

  const connectedByGithubId = useMemo(() => {
    const map = new Map();
    for (const repo of connectedRepos) {
      map.set(repo.githubRepoId, repo);
    }
    return map;
  }, [connectedRepos]);

  const filteredRepositories = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    if (!query) return repoData.repositories;
    return repoData.repositories.filter(
      (repo) =>
        repo.name?.toLowerCase().includes(query) ||
        repo.fullName?.toLowerCase().includes(query) ||
        repo.description?.toLowerCase().includes(query) ||
        repo.language?.toLowerCase().includes(query)
    );
  }, [repoData.repositories, searchQuery]);

  const toggleRepositorySelection = (githubRepoId) => {
    if (connectedByGithubId.has(githubRepoId)) {
      return;
    }
    setSuccessMessage('');
    setSelectedRepoIds((prev) => {
      const next = new Set(prev);
      if (next.has(githubRepoId)) {
        next.delete(githubRepoId);
      } else {
        next.add(githubRepoId);
      }
      return next;
    });
  };

  const handleAddToWorkspace = async () => {
    const idsToAdd = Array.from(selectedRepoIds).filter((id) => !connectedByGithubId.has(id));
    if (idsToAdd.length === 0) return;

    setSavingSelection(true);
    setError('');
    setSuccessMessage('');
    try {
      const added = await connectRepositories(idsToAdd);
      setConnectedRepos((prev) => [...added, ...prev]);
      setSelectedRepoIds(new Set());
      setSuccessMessage(
        `Added ${added.length} ${added.length === 1 ? 'repository' : 'repositories'} to your workspace.`
      );
    } catch (err) {
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(err.message || 'Failed to add repositories to workspace.');
    } finally {
      setSavingSelection(false);
    }
  };

  const handleStartIndexing = async (repo) => {
    setStartingIndexId(repo.id);
    setError('');
    setSuccessMessage('');
    try {
      const status = await startRepositoryIndexing(repo.id);
      setProgressByRepoId((prev) => ({ ...prev, [repo.id]: status }));
      setConnectedRepos((prev) =>
        prev.map((item) =>
          item.id === repo.id
            ? { ...item, indexingStatus: status.indexingStatus, indexingError: null }
            : item
        )
      );
      setSuccessMessage(`Started background indexing for ${repo.fullName}.`);
    } catch (err) {
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(err.message || 'Could not start repository indexing.');
      await loadConnectedRepositories();
    } finally {
      setStartingIndexId(null);
    }
  };

  const handleRemoveFromWorkspace = async (connectedRepo) => {
    setRemovingId(connectedRepo.id);
    setError('');
    setSuccessMessage('');
    try {
      await disconnectRepository(connectedRepo.id);
      setConnectedRepos((prev) => prev.filter((item) => item.id !== connectedRepo.id));
      if (viewingFilesRepo?.id === connectedRepo.id) {
        setViewingFilesRepo(null);
      }
      if (chatUrlState.repoId === connectedRepo.id) {
        writeChatUrlState(null, null, { replace: true });
        setChatUrlState({
          rawRepoId: null,
          rawConversationId: null,
          repoId: null,
          conversationId: null,
        });
      }
      setSuccessMessage(`Removed ${connectedRepo.fullName} from your workspace.`);
    } catch (err) {
      if (err instanceof UnauthorizedError) {
        onSessionExpired(err.message);
        return;
      }
      setError(err.message || 'Failed to remove repository from workspace.');
    } finally {
      setRemovingId(null);
    }
  };

  const handleOpenChat = (repo) => {
    writeChatUrlState(repo.id, null);
    setChatUrlState({
      rawRepoId: String(repo.id),
      rawConversationId: null,
      repoId: repo.id,
      conversationId: null,
    });
  };

  const handleCloseChat = useCallback(() => {
    writeChatUrlState(null, null);
    setChatUrlState({
      rawRepoId: null,
      rawConversationId: null,
      repoId: null,
      conversationId: null,
    });
  }, []);

  const handleSelectConversation = useCallback(
    (conversationId) => {
      if (!chattingRepo) return;
      writeChatUrlState(chattingRepo.id, conversationId);
      setChatUrlState({
        rawRepoId: String(chattingRepo.id),
        rawConversationId: conversationId ? String(conversationId) : null,
        repoId: chattingRepo.id,
        conversationId: conversationId || null,
      });
    },
    [chattingRepo]
  );

  const handleClearConversation = useCallback(
    ({ replace = false } = {}) => {
      if (!chattingRepo) return;
      writeChatUrlState(chattingRepo.id, null, { replace });
      setChatUrlState({
        rawRepoId: String(chattingRepo.id),
        rawConversationId: null,
        repoId: chattingRepo.id,
        conversationId: null,
      });
    },
    [chattingRepo]
  );

  const handleRefreshAll = () => {
    loadRepositories(page, perPage);
    loadConnectedRepositories();
  };

  const handleLogout = async () => {
    setLoggingOut(true);
    setError('');
    try {
      await logoutUser();
      onLoggedOut();
    } catch (err) {
      setError(err.message || 'Logout failed.');
    } finally {
      setLoggingOut(false);
    }
  };

  const handlePerPageChange = (event) => {
    setPerPage(Number(event.target.value));
    setPage(1);
  };

  return (
    <div className="dashboard-shell">
      <header className="topbar">
        <div className="topbar-inner">
          <div className="topbar-brand">
            <span className="brand-badge">Git_RAG</span>
            <span className="topbar-title">Repository Assistant</span>
          </div>

          <div className="user-menu">
            {user.avatarUrl && (
              <img
                src={user.avatarUrl}
                alt={`${user.username} avatar`}
                className="avatar"
              />
            )}
            <div className="user-meta">
              <span className="user-name">{user.name || user.username}</span>
              <span className="user-sub">
                @{user.username}
                {user.email ? ` • ${user.email}` : ''}
              </span>
            </div>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={handleLogout}
              disabled={loggingOut}
            >
              {loggingOut ? 'Signing out...' : 'Sign out'}
            </button>
          </div>
        </div>
      </header>

      <main className="content">
        {error && (
          <div className="alert alert-error" role="alert">
            {error}
          </div>
        )}

        {successMessage && (
          <div className="alert alert-success" role="status">
            {successMessage}
          </div>
        )}

        <section className="workspace-section">
          <div className="section-header">
            <div>
              <h2>Connected Workspace</h2>
              <p className="muted">
                {loadingConnected
                  ? 'Loading connected repositories...'
                  : `${connectedRepos.length} ${connectedRepos.length === 1 ? 'repository' : 'repositories'} persisted in your workspace`}
              </p>
            </div>
          </div>

          {loadingConnected ? (
            <div className="status-box">Loading your workspace...</div>
          ) : connectedRepos.length === 0 ? (
            <div className="status-box">
              No repositories connected yet. Select one or more repositories below and click{' '}
              <strong>Add to Workspace</strong>.
            </div>
          ) : (
            <div className="repo-grid">
              {connectedRepos.map((repo) => {
                const live = progressByRepoId[repo.id];
                const isRunning = repo.indexingStatus === 'INDEXING';
                const total = live?.totalFiles || 0;
                const processed = live?.processedFiles || 0;
                const pct = total > 0 ? Math.min(100, Math.round((processed / total) * 100)) : 0;

                return (
                  <article key={repo.id} className="repo-card repo-card-connected">
                    <div className="repo-card-header">
                      <a
                        href={repo.htmlUrl}
                        target="_blank"
                        rel="noreferrer"
                        className="repo-name"
                      >
                        {repo.fullName}
                      </a>
                      <div className="badge-group">
                        <span
                          className={`pill ${repo.visibility === 'PRIVATE' ? 'pill-private' : 'pill-public'}`}
                        >
                          {repo.visibility === 'PRIVATE' ? 'Private' : 'Public'}
                        </span>
                        <span className={`pill ${getStatusBadgeClass(repo.indexingStatus)}`}>
                          {repo.indexingStatus}
                        </span>
                      </div>
                    </div>

                    <p className="repo-description">
                      {repo.description || 'No description provided.'}
                    </p>

                    {isRunning && (
                      <div className="progress-panel">
                        <div className="progress-meta">
                          <span>Stage: {live?.stage || 'INDEXING'}</span>
                          <span>
                            {total > 0 ? `${processed} / ${total} files (${pct}%)` : 'Preparing...'}
                          </span>
                        </div>
                        <div className="progress-track">
                          <div className="progress-fill" style={{ width: `${total > 0 ? pct : 20}%` }} />
                        </div>
                      </div>
                    )}

                    {repo.indexingStatus === 'FAILED' && repo.indexingError && (
                      <div className="repo-error-note" role="alert">
                        {repo.indexingError}
                      </div>
                    )}

                    <div className="repo-meta-row">
                      <span>Branch: {repo.defaultBranch || 'main'}</span>
                      {repo.language && <span>Language: {repo.language}</span>}
                      <span>Files: {repo.indexedFileCount ?? 0}</span>
                      {repo.lastIndexedCommitSha && (
                        <span>Commit: {repo.lastIndexedCommitSha.slice(0, 7)}</span>
                      )}
                      <span>Updated {formatDate(repo.githubUpdatedAt)}</span>
                    </div>

                    <div className="repo-actions">
                      <button
                        type="button"
                        className="btn btn-primary btn-sm"
                        onClick={() => handleStartIndexing(repo)}
                        disabled={isRunning || startingIndexId === repo.id}
                      >
                        {startingIndexId === repo.id
                          ? 'Starting...'
                          : getIndexButtonLabel(repo.indexingStatus)}
                      </button>

                      <button
                        type="button"
                        className="btn btn-secondary btn-sm"
                        onClick={() => handleOpenChat(repo)}
                        disabled={removingId === repo.id}
                      >
                        {chattingRepo?.id === repo.id ? 'Chat Open' : 'Chat'}
                      </button>

                      {(repo.indexedFileCount > 0 || repo.indexingStatus === 'INDEXED') && (
                        <button
                          type="button"
                          className="btn btn-secondary btn-sm"
                          onClick={() => setViewingFilesRepo(repo)}
                        >
                          View Files ({repo.indexedFileCount ?? 0})
                        </button>
                      )}

                      <button
                        type="button"
                        className="btn btn-danger-outline"
                        onClick={() => handleRemoveFromWorkspace(repo)}
                        disabled={isRunning || removingId === repo.id}
                      >
                        {removingId === repo.id ? 'Removing...' : 'Remove'}
                      </button>
                    </div>
                  </article>
                );
              })}
            </div>
          )}
        </section>

        <section className="catalog-section">
          <div className="toolbar">
            <div>
              <h2>Your GitHub Repositories</h2>
              <p className="muted">
                Showing page {repoData.page}
                {repoData.lastPage ? ` of ${repoData.lastPage}` : ''} ({repoData.repositories.length}{' '}
                loaded)
                {selectedRepoIds.size > 0 ? ` • ${selectedRepoIds.size} selected across pages` : ''}
              </p>
            </div>

            <div className="toolbar-controls">
              <input
                type="search"
                className="search-input"
                placeholder="Filter loaded repositories..."
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                aria-label="Filter repositories"
              />

              <select
                className="select-input"
                value={perPage}
                onChange={handlePerPageChange}
                aria-label="Repositories per page"
              >
                <option value={12}>12 / page</option>
                <option value={20}>20 / page</option>
                <option value={30}>30 / page</option>
              </select>

              <button
                type="button"
                className="btn btn-secondary"
                onClick={handleRefreshAll}
                disabled={loadingRepos}
              >
                Refresh
              </button>

              {selectedRepoIds.size > 0 && (
                <button
                  type="button"
                  className="btn btn-secondary"
                  onClick={() => setSelectedRepoIds(new Set())}
                  disabled={savingSelection}
                >
                  Clear ({selectedRepoIds.size})
                </button>
              )}

              <button
                type="button"
                className="btn btn-primary"
                onClick={handleAddToWorkspace}
                disabled={savingSelection || selectedRepoIds.size === 0}
              >
                {savingSelection
                  ? 'Adding...'
                  : `Add to Workspace${selectedRepoIds.size > 0 ? ` (${selectedRepoIds.size})` : ''}`}
              </button>
            </div>
          </div>

          {loadingRepos ? (
            <div className="status-box">Loading your repositories from GitHub...</div>
          ) : filteredRepositories.length === 0 ? (
            <div className="status-box">
              {searchQuery
                ? 'No repositories on this page match your filter.'
                : 'No repositories found for this GitHub account.'}
            </div>
          ) : (
            <section className="repo-grid">
              {filteredRepositories.map((repo) => {
                const connectedEntry = connectedByGithubId.get(repo.id);
                const isConnected = Boolean(connectedEntry);
                const isSelected = selectedRepoIds.has(repo.id);

                return (
                  <article
                    key={repo.id}
                    className={`repo-card ${isSelected ? 'repo-card-selected' : ''} ${
                      isConnected ? 'repo-card-connected' : ''
                    }`}
                  >
                    <div className="repo-card-header">
                      <label className="repo-select-label">
                        <input
                          type="checkbox"
                          className="repo-checkbox"
                          checked={isConnected || isSelected}
                          disabled={isConnected || savingSelection}
                          onChange={() => toggleRepositorySelection(repo.id)}
                          aria-label={`Select ${repo.fullName}`}
                        />
                        <a
                          href={repo.htmlUrl}
                          target="_blank"
                          rel="noreferrer"
                          className="repo-name"
                        >
                          {repo.fullName}
                        </a>
                      </label>

                      <div className="badge-group">
                        <span className={`pill ${repo.isPrivate ? 'pill-private' : 'pill-public'}`}>
                          {repo.isPrivate ? 'Private' : 'Public'}
                        </span>
                        {isConnected && (
                          <span className="pill pill-connected">Connected</span>
                        )}
                      </div>
                    </div>

                    <p className="repo-description">
                      {repo.description || 'No description provided.'}
                    </p>

                    <div className="repo-footer">
                      <span>Branch: {repo.defaultBranch || 'main'}</span>
                      {repo.language && <span>{repo.language}</span>}
                      <span>Updated {formatDate(repo.updatedAt)}</span>
                    </div>
                  </article>
                );
              })}
            </section>
          )}

          <nav className="pagination" aria-label="Repository pagination">
            <button
              type="button"
              className="btn btn-secondary"
              disabled={loadingRepos || !repoData.hasPrevious}
              onClick={() => setPage(repoData.previousPage ?? Math.max(1, page - 1))}
            >
              Previous
            </button>

            <span className="muted">
              Page {repoData.page}
              {repoData.lastPage ? ` of ${repoData.lastPage}` : ''}
            </span>

            <button
              type="button"
              className="btn btn-secondary"
              disabled={loadingRepos || !repoData.hasNext}
              onClick={() => setPage(repoData.nextPage ?? page + 1)}
            >
              Next
            </button>
          </nav>
        </section>
      </main>

      {viewingFilesRepo && (
        <IndexedFilesModal
          repo={viewingFilesRepo}
          onClose={() => setViewingFilesRepo(null)}
          onSessionExpired={onSessionExpired}
        />
      )}

      {chattingRepo && (
        <RepositoryChatModal
          repo={chattingRepo}
          activeConversationId={chatUrlState.conversationId}
          onSelectConversation={handleSelectConversation}
          onClearConversation={handleClearConversation}
          onClose={handleCloseChat}
          onSessionExpired={onSessionExpired}
        />
      )}
    </div>
  );
}
