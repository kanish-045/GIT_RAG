const API_BASE_URL =
  import.meta.env.VITE_API_BASE_URL?.replace(/\/+$/, '') || 'http://localhost:8080';

export class UnauthorizedError extends Error {
  constructor(message = 'Authentication required') {
    super(message);
    this.name = 'UnauthorizedError';
  }
}

function getCookie(name) {
  const prefix = `${name}=`;
  const cookies = document.cookie ? document.cookie.split('; ') : [];
  for (const cookie of cookies) {
    if (cookie.startsWith(prefix)) {
      return decodeURIComponent(cookie.slice(prefix.length));
    }
  }
  return null;
}

async function getCsrfHeaders() {
  let xsrfToken = getCookie('XSRF-TOKEN');
  if (!xsrfToken) {
    await fetchCurrentUser();
    xsrfToken = getCookie('XSRF-TOKEN');
  }
  return xsrfToken ? { 'X-XSRF-TOKEN': xsrfToken } : {};
}

async function parseErrorOrThrow(response, fallbackMessage) {
  const errorBody = await response.json().catch(() => null);
  const message = errorBody?.message || fallbackMessage;
  if (response.status === 401) {
    throw new UnauthorizedError(message || 'Your session has expired.');
  }
  throw new Error(message);
}

export function getGitHubLoginUrl() {
  return `${API_BASE_URL}/api/auth/github`;
}

export async function fetchCurrentUser() {
  const response = await fetch(`${API_BASE_URL}/api/auth/me`, {
    method: 'GET',
    credentials: 'include',
  });

  if (response.status === 401) {
    return null;
  }

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Unable to verify session.');
  }

  return response.json();
}

export async function fetchRepositories(page = 1, perPage = 12) {
  const params = new URLSearchParams({
    page: String(page),
    per_page: String(perPage),
  });

  const response = await fetch(`${API_BASE_URL}/api/github/repositories?${params}`, {
    method: 'GET',
    credentials: 'include',
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to load repositories.');
  }

  return response.json();
}

export async function fetchConnectedRepositories() {
  const response = await fetch(`${API_BASE_URL}/api/connected-repositories`, {
    method: 'GET',
    credentials: 'include',
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to load connected workspace repositories.');
  }

  return response.json();
}

export async function connectRepositories(githubRepoIds) {
  const csrfHeaders = await getCsrfHeaders();
  const response = await fetch(`${API_BASE_URL}/api/connected-repositories`, {
    method: 'POST',
    credentials: 'include',
    headers: {
      'Content-Type': 'application/json',
      ...csrfHeaders,
    },
    body: JSON.stringify({ githubRepoIds }),
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to add repositories to workspace.');
  }

  return response.json();
}

export async function disconnectRepository(connectedRepoId) {
  const csrfHeaders = await getCsrfHeaders();
  const response = await fetch(`${API_BASE_URL}/api/connected-repositories/${connectedRepoId}`, {
    method: 'DELETE',
    credentials: 'include',
    headers: csrfHeaders,
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to remove repository from workspace.');
  }

  return response.json();
}

export async function startRepositoryIndexing(connectedRepoId) {
  const csrfHeaders = await getCsrfHeaders();
  const response = await fetch(`${API_BASE_URL}/api/connected-repositories/${connectedRepoId}/index`, {
    method: 'POST',
    credentials: 'include',
    headers: csrfHeaders,
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to start repository indexing.');
  }

  return response.json();
}

export async function fetchIndexingStatus(connectedRepoId) {
  const response = await fetch(
    `${API_BASE_URL}/api/connected-repositories/${connectedRepoId}/index/status`,
    {
      method: 'GET',
      credentials: 'include',
    }
  );

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to fetch indexing status.');
  }

  return response.json();
}

export async function fetchIndexedFiles(connectedRepoId) {
  const response = await fetch(
    `${API_BASE_URL}/api/connected-repositories/${connectedRepoId}/files`,
    {
      method: 'GET',
      credentials: 'include',
    }
  );

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to load indexed files.');
  }

  return response.json();
}

export async function fetchIndexedFileDetail(connectedRepoId, fileId) {
  const response = await fetch(
    `${API_BASE_URL}/api/connected-repositories/${connectedRepoId}/files/${fileId}`,
    {
      method: 'GET',
      credentials: 'include',
    }
  );

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Failed to load file contents.');
  }

  return response.json();
}

export async function logoutUser() {
  const csrfHeaders = await getCsrfHeaders();
  const response = await fetch(`${API_BASE_URL}/api/auth/logout`, {
    method: 'POST',
    credentials: 'include',
    headers: csrfHeaders,
  });

  if (!response.ok) {
    await parseErrorOrThrow(response, 'Logout failed.');
  }

  return response.json();
}

function requirePositiveId(value, label) {
  if (typeof value === 'boolean' || (typeof value === 'string' && value.trim() === '')) {
    throw new Error(`Invalid ${label}.`);
  }
  const parsed = Number(value);
  if (!Number.isSafeInteger(parsed) || parsed <= 0) {
    throw new Error(`Invalid ${label}.`);
  }
  return parsed;
}

function buildAskPayload(question, topK) {
  if (typeof question !== 'string' || !question.trim()) {
    throw new Error('Question must not be blank.');
  }
  const payload = { question: question.trim() };
  if (topK !== undefined && topK !== null && topK !== '') {
    payload.topK = requirePositiveId(topK, 'topK');
  }
  return payload;
}

async function requestJson(
  path,
  { method = 'GET', body, fallbackError, requiresCsrf = false } = {}
) {
  const headers = {};
  if (requiresCsrf) {
    Object.assign(headers, await getCsrfHeaders());
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }

  const options = {
    method,
    credentials: 'include',
  };
  if (Object.keys(headers).length > 0) {
    options.headers = headers;
  }
  if (body !== undefined) {
    options.body = JSON.stringify(body);
  }

  const response = await fetch(`${API_BASE_URL}${path}`, options);

  if (!response.ok) {
    await parseErrorOrThrow(response, fallbackError);
  }

  return response.json();
}

export async function fetchConversations(repositoryId) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  return requestJson(`/api/connected-repositories/${repoId}/conversations`, {
    fallbackError: 'Failed to load conversations.',
  });
}

export async function createConversation(repositoryId, title) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  const trimmedTitle = typeof title === 'string' ? title.trim() : '';
  const body = trimmedTitle ? { title: trimmedTitle } : {};
  return requestJson(`/api/connected-repositories/${repoId}/conversations`, {
    method: 'POST',
    body,
    requiresCsrf: true,
    fallbackError: 'Failed to create conversation.',
  });
}

export async function fetchConversationDetail(repositoryId, conversationId) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  const convId = requirePositiveId(conversationId, 'conversationId');
  return requestJson(`/api/connected-repositories/${repoId}/conversations/${convId}`, {
    fallbackError: 'Failed to load conversation messages.',
  });
}

export async function deleteConversation(repositoryId, conversationId) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  const convId = requirePositiveId(conversationId, 'conversationId');
  return requestJson(`/api/connected-repositories/${repoId}/conversations/${convId}`, {
    method: 'DELETE',
    requiresCsrf: true,
    fallbackError: 'Failed to delete conversation.',
  });
}

export async function sendConversationMessage(repositoryId, conversationId, question, topK) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  const convId = requirePositiveId(conversationId, 'conversationId');
  const body = buildAskPayload(question, topK);
  return requestJson(`/api/connected-repositories/${repoId}/conversations/${convId}/messages`, {
    method: 'POST',
    body,
    requiresCsrf: true,
    fallbackError: 'Failed to send conversation message.',
  });
}

export async function askRepositoryQuestion(repositoryId, question, topK) {
  const repoId = requirePositiveId(repositoryId, 'repositoryId');
  const body = buildAskPayload(question, topK);
  return requestJson(`/api/connected-repositories/${repoId}/ask`, {
    method: 'POST',
    body,
    requiresCsrf: true,
    fallbackError: 'Failed to ask repository question.',
  });
}
