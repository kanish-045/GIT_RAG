import { useEffect, useMemo, useState } from 'react';
import {
  fetchIndexedFileDetail,
  fetchIndexedFiles,
  UnauthorizedError,
} from '../api/client';

function formatBytes(bytes) {
  if (bytes == null) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export default function IndexedFilesModal({ repo, onClose, onSessionExpired }) {
  const [files, setFiles] = useState([]);
  const [selectedFileId, setSelectedFileId] = useState(null);
  const [fileDetail, setFileDetail] = useState(null);
  const [search, setSearch] = useState('');
  const [languageFilter, setLanguageFilter] = useState('');
  const [loadingList, setLoadingList] = useState(true);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    let active = true;
    async function loadFiles() {
      setLoadingList(true);
      setError('');
      try {
        const list = await fetchIndexedFiles(repo.id);
        if (!active) return;
        setFiles(list);
        if (list.length > 0) {
          setSelectedFileId(list[0].id);
        }
      } catch (err) {
        if (!active) return;
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
          return;
        }
        setError(err.message || 'Unable to load indexed files.');
      } finally {
        if (active) setLoadingList(false);
      }
    }
    loadFiles();
    return () => {
      active = false;
    };
  }, [repo.id, onSessionExpired]);

  useEffect(() => {
    if (!selectedFileId) {
      setFileDetail(null);
      return;
    }
    let active = true;
    async function loadDetail() {
      setLoadingDetail(true);
      setError('');
      try {
        const detail = await fetchIndexedFileDetail(repo.id, selectedFileId);
        if (!active) return;
        setFileDetail(detail);
      } catch (err) {
        if (!active) return;
        if (err instanceof UnauthorizedError) {
          onSessionExpired(err.message);
          return;
        }
        setError(err.message || 'Unable to load file content.');
      } finally {
        if (active) setLoadingDetail(false);
      }
    }
    loadDetail();
    return () => {
      active = false;
    };
  }, [repo.id, selectedFileId, onSessionExpired]);

  const availableLanguages = useMemo(() => {
    const langs = new Set(files.map((f) => f.language).filter(Boolean));
    return Array.from(langs).sort();
  }, [files]);

  const filteredFiles = useMemo(() => {
    const q = search.trim().toLowerCase();
    return files.filter((file) => {
      const matchesLang = !languageFilter || file.language === languageFilter;
      const matchesQuery =
        !q ||
        file.filePath.toLowerCase().includes(q) ||
        file.fileName.toLowerCase().includes(q);
      return matchesLang && matchesQuery;
    });
  }, [files, search, languageFilter]);

  return (
    <div className="modal-backdrop" role="dialog" aria-modal="true" aria-label="Indexed files viewer">
      <div className="modal-panel">
        <header className="modal-header">
          <div>
            <h3>{repo.fullName} — Indexed Files</h3>
            <p className="muted">
              {files.length} indexed {files.length === 1 ? 'file' : 'files'}
              {repo.lastIndexedCommitSha
                ? ` • Commit ${repo.lastIndexedCommitSha.slice(0, 7)}`
                : ''}
            </p>
          </div>
          <button type="button" className="btn btn-secondary" onClick={onClose}>
            Close
          </button>
        </header>

        {error && (
          <div className="alert alert-error" role="alert">
            {error}
          </div>
        )}

        <div className="modal-filters">
          <input
            type="search"
            className="search-input"
            placeholder="Filter file path..."
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          <select
            className="select-input"
            value={languageFilter}
            onChange={(e) => setLanguageFilter(e.target.value)}
            aria-label="Filter by language"
          >
            <option value="">All languages</option>
            {availableLanguages.map((lang) => (
              <option key={lang} value={lang}>
                {lang}
              </option>
            ))}
          </select>
        </div>

        <div className="files-split">
          <aside className="files-list" aria-label="Indexed file list">
            {loadingList ? (
              <div className="muted">Loading files...</div>
            ) : filteredFiles.length === 0 ? (
              <div className="muted">No matching indexed files.</div>
            ) : (
              filteredFiles.map((file) => (
                <button
                  key={file.id}
                  type="button"
                  className={`file-list-item ${selectedFileId === file.id ? 'file-list-item-active' : ''}`}
                  onClick={() => setSelectedFileId(file.id)}
                >
                  <span className="file-item-path">{file.filePath}</span>
                  <span className="file-item-meta">
                    {file.language} • {formatBytes(file.fileSize)}
                  </span>
                </button>
              ))
            )}
          </aside>

          <section className="file-preview" aria-label="Source code preview">
            {loadingDetail ? (
              <div className="muted">Loading source code...</div>
            ) : !fileDetail ? (
              <div className="muted">Select a file on the left to inspect its extracted content.</div>
            ) : (
              <>
                <div className="file-preview-header">
                  <strong>{fileDetail.filePath}</strong>
                  <span className="muted">
                    {fileDetail.language} • {formatBytes(fileDetail.fileSize)} • SHA{' '}
                    {fileDetail.githubBlobSha?.slice(0, 7)}
                  </span>
                </div>
                <pre className="code-viewer">
                  <code>{fileDetail.content}</code>
                </pre>
              </>
            )}
          </section>
        </div>
      </div>
    </div>
  );
}
