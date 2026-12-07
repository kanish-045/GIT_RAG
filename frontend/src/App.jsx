import { useCallback, useEffect, useState } from 'react';
import { fetchCurrentUser } from './api/client';
import DashboardPage from './components/DashboardPage';
import LoginPage from './components/LoginPage';

function getInitialAuthError() {
  const params = new URLSearchParams(window.location.search);
  const errorParam = params.get('error');
  if (errorParam === 'github_auth_failed') {
    return 'GitHub authentication failed or was cancelled. Please try again.';
  }
  return '';
}

function replacePath(path, { preserveSearch = false } = {}) {
  const targetUrl = preserveSearch ? `${path}${window.location.search}` : path;
  const currentUrl = `${window.location.pathname}${window.location.search}`;
  if (currentUrl !== targetUrl && window.location.pathname !== path) {
    window.history.replaceState({}, '', targetUrl);
  } else if (!preserveSearch && window.location.search && window.location.pathname === path) {
    window.history.replaceState({}, '', path);
  }
}

export default function App() {
  const [user, setUser] = useState(null);
  const [checkingAuth, setCheckingAuth] = useState(true);
  const [authError, setAuthError] = useState(getInitialAuthError);

  useEffect(() => {
    let active = true;
    async function loadSession() {
      try {
        const profile = await fetchCurrentUser();
        if (!active) return;
        if (profile) {
          setUser(profile);
          setAuthError('');
          replacePath('/dashboard', { preserveSearch: true });
        } else {
          setUser(null);
          replacePath('/login');
        }
      } catch (err) {
        if (!active) return;
        setUser(null);
        setAuthError(err.message || 'Unable to verify authentication status.');
      } finally {
        if (active) setCheckingAuth(false);
      }
    }
    loadSession();
    return () => {
      active = false;
    };
  }, []);

  const handleLoggedOut = useCallback(() => {
    setUser(null);
    setAuthError('');
    replacePath('/login');
  }, []);

  const handleSessionExpired = useCallback((message) => {
    setUser(null);
    setAuthError(message || 'Your session expired. Please sign in again.');
    replacePath('/login');
  }, []);

  if (checkingAuth) {
    return (
      <main className="auth-shell">
        <div className="status-box">Checking your session...</div>
      </main>
    );
  }

  if (!user) {
    return <LoginPage authError={authError} />;
  }

  return (
    <DashboardPage
      user={user}
      onLoggedOut={handleLoggedOut}
      onSessionExpired={handleSessionExpired}
    />
  );
}
