import request from './request';
import type { Role } from './auth';

export interface Profile {
  id: number;
  username: string;
  nickname: string;
  role: Role;
  avatarUrl: string | null;
  phone: string | null;
  wechat: string | null;
  greetingMessage: string | null;
}
export interface ProfileUpdate {
  username: string;
  nickname: string;
  phone: string;
  wechat: string;
  greetingMessage: string;
}
export interface PasswordChange { currentPassword: string; newPassword: string }

export const profileApi = {
  get() {
    return request.get<Profile>('/api/profile');
  },
  update(input: ProfileUpdate) {
    return request.put<Profile>('/api/profile', input);
  },
  changePassword(input: PasswordChange) {
    return request.post<void>('/api/profile/password', input);
  },
  uploadAvatar(file: File) {
    const body = new FormData();
    body.append('file', file);
    return request.upload<Profile>('/api/profile/avatar', body);
  },
  deleteAvatar() {
    return request.delete<Profile>('/api/profile/avatar');
  },
};
