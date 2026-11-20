import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { authApi, type AuthSession, type Credentials, type Role } from '../api/auth';
import { SESSION_EXPIRED, setCsrfToken } from '../api/sessionCredentials';
import { ROUTES } from '../constants/routes';

export const ROLE_NAMES: Record<Role, string> = { HR: 'HR', CANDIDATE: '求职者', ADMIN: '平台管理员' };
export const ROLE_HOME: Record<Role, string> = { HR: ROUTES.hrJobs, CANDIDATE: ROUTES.resumeHistory, ADMIN: '/admin' };

const AuthContext = createContext<{
  session: AuthSession | null;
  loading: boolean;
  login: (input: Credentials) => Promise<void>;
  logout: () => Promise<void>;
  refreshSession: () => Promise<void>;
} | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<AuthSession | null>(null);
  const [loading, setLoading] = useState(true);
  useEffect(() => {
    let active = true;
    const reset = () => {
      setCsrfToken(null);
      setSession(null);
    };
    window.addEventListener(SESSION_EXPIRED, reset);
    void authApi.session().then(value => { if (active) setSession(value); }, () => {})
      .finally(() => { if (active) setLoading(false); });
    return () => {
      active = false;
      window.removeEventListener(SESSION_EXPIRED, reset);
    };
  }, []);

  return <AuthContext.Provider value={{
    session, loading,
    login: async input => { setSession(await authApi.login(input)); },
    logout: async () => { await authApi.logout(); setSession(null); },
    refreshSession: async () => { setSession(await authApi.session()); },
  }}>{children}</AuthContext.Provider>;
}

export function useAuth() {
  const auth = useContext(AuthContext);
  if (!auth) throw new Error('AuthProvider is missing');
  return auth;
}
