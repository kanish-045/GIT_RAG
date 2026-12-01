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
    const errorBody = await response.json().catch(() => null);
    throw new Error(errorBody?.message || 'Unable to verify session.');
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

  if (response.status === 401) {
    const errorBody = await response.json().catch(() => null);
    throw new UnauthorizedError(errorBody?.message || 'Your session has expired.');
  }

  if (!response.ok) {
    const errorBody = await response.json().catch(() => null);
    throw new Error(errorBody?.message || 'Failed to load repositories.');
  }

  return response.json();
}

export async function logoutUser() {
  let xsrfToken = getCookie('XSRF-TOKEN');
  if (!xsrfToken) {
    await fetchCurrentUser();
    xsrfToken = getCookie('XSRF-TOKEN');
  }

  const response = await fetch(`${API_BASE_URL}/api/auth/logout`, {
    method: 'POST',
    credentials: 'include',
    headers: xsrfToken ? { 'X-XSRF-TOKEN': xsrfToken } : {},
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => null);
    throw new Error(errorBody?.message || 'Logout failed.');
  }

  return response.json();
}
