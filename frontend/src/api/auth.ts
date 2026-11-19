import request from './request';
import { setCsrfToken } from './sessionCredentials';

export type Role = 'HR' | 'CANDIDATE' | 'ADMIN';
export interface Account { id: number; username: string; nickname: string; role: Role; avatarUrl: string | null }
export interface AuthSession {
  account: Account | null;
  csrfToken: string;
  sharedWorkspaceEnabled: boolean;
}
export interface Credentials { username: string; password: string; role: Role }

function accept(session: AuthSession) {
  if (!session || typeof session.csrfToken !== 'string') throw new Error('登录服务返回了无效响应');
  setCsrfToken(session.csrfToken);
  return session;
}

let refreshing: Promise<AuthSession> | undefined;
export const authApi = {
  session() {
    refreshing ??= request.get<AuthSession>('/api/auth/session').then(accept)
      .finally(() => { refreshing = undefined; });
    return refreshing;
  },
  async register(input: Credentials) {
    await this.session();
    await request.post<void>('/api/auth/register', input);
  },
  async login(input: Credentials) {
    await this.session();
    return accept(await request.post<AuthSession>('/api/auth/login', input));
  },
  async logout() {
    await request.post<void>('/api/auth/logout');
    setCsrfToken(null);
  },
};
