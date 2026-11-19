import type { Role } from './auth';
import request from './request';

export interface ManagedAccount {
  id: number;
  username: string;
  nickname: string;
  role: Role;
  enabled: boolean;
  createdAt: string;
}

export const adminAccountsApi = {
  list() {
    return request.get<ManagedAccount[]>('/api/admin/accounts');
  },
  create(username: string, password: string) {
    return request.post<ManagedAccount>('/api/admin/accounts', { username, password });
  },
  setEnabled(id: number, enabled: boolean) {
    return request.patch<ManagedAccount>(`/api/admin/accounts/${id}/enabled`, { enabled });
  },
  delete(id: number) {
    return request.delete<void>(`/api/admin/accounts/${id}`);
  },
};
