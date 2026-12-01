import { useCallback, useEffect, useMemo, useState } from 'react';
import { fetchRepositories, logoutUser, UnauthorizedError } from '../api/client';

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
  const [page, setPage] = useState(1);
  const [perPage, setPerPage] = useState(12);
  const [searchQuery, setSearchQuery] = useState('');
  const [loading, setLoading] = useState(true);
  const [loggingOut, setLoggingOut] = useState(false);
  const [error, setError] = useState('');

  const loadRepositories = useCallback(
    async (targetPage, targetPerPage) => {
      setLoading(true);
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
        setLoading(false);
      }
    },
    [onSessionExpired]
  );

  useEffect(() => {
    loadRepositories(page, perPage);
  }, [page, perPage, loadRepositories]);

  const filteredRepositories = useMemo(() => {
    const query = searchQuery.trim().toLowerCase();
    if (!query) return repoData.repositories;
    return repoData.repositories.filter(
      (repo) =>
        repo.name?.toLowerCase().includes(query) ||
        repo.fullName?.toLowerCase().includes(query) ||
        repo.description?.toLowerCase().includes(query)
    );
  }, [repoData.repositories, searchQuery]);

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
        <section className="toolbar">
          <div>
            <h2>Your GitHub Repositories</h2>
            <p className="muted">
              Showing page {repoData.page}
              {repoData.lastPage ? ` of ${repoData.lastPage}` : ''} ({repoData.repositories.length}{' '}
              loaded)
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
              onClick={() => loadRepositories(page, perPage)}
              disabled={loading}
            >
              Refresh
            </button>
          </div>
        </section>

        {error && (
          <div className="alert alert-error" role="alert">
            {error}
          </div>
        )}

        {loading ? (
          <div className="status-box">Loading your repositories from GitHub...</div>
        ) : filteredRepositories.length === 0 ? (
          <div className="status-box">
            {searchQuery
              ? 'No repositories on this page match your filter.'
              : 'No repositories found for this GitHub account.'}
          </div>
        ) : (
          <section className="repo-grid">
            {filteredRepositories.map((repo) => (
              <article key={repo.id} className="repo-card">
                <div className="repo-card-header">
                  <a
                    href={repo.htmlUrl}
                    target="_blank"
                    rel="noreferrer"
                    className="repo-name"
                  >
                    {repo.fullName}
                  </a>
                  <span className={`pill ${repo.isPrivate ? 'pill-private' : 'pill-public'}`}>
                    {repo.isPrivate ? 'Private' : 'Public'}
                  </span>
                </div>

                <p className="repo-description">
                  {repo.description || 'No description provided.'}
                </p>

                <div className="repo-footer">
                  <span>Branch: {repo.defaultBranch || 'main'}</span>
                  <span>Updated {formatDate(repo.updatedAt)}</span>
                </div>
              </article>
            ))}
          </section>
        )}

        <nav className="pagination" aria-label="Repository pagination">
          <button
            type="button"
            className="btn btn-secondary"
            disabled={loading || !repoData.hasPrevious}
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
            disabled={loading || !repoData.hasNext}
            onClick={() => setPage(repoData.nextPage ?? page + 1)}
          >
            Next
          </button>
        </nav>
      </main>
    </div>
  );
}
