import request from './request';
import type { HireUJob } from './hireuJobs';
import type { OnlineResume } from './hireuResume';

export type ConversationStatus = 'ACTIVE' | 'DECLINED_PENDING' | 'CLOSED';
export type ContactStatus = 'LOCKED' | 'AVAILABLE' | 'PENDING' | 'SHARED';
export type ResumeShareStatus = 'LOCKED' | 'AVAILABLE' | 'PENDING' | 'SHARED';

export interface ConversationMessage {
  id: number;
  senderAccountId: number;
  messageType: string;
  content: string;
  createdAt: string;
}

export interface ConversationListItem {
  id: number;
  status: ConversationStatus;
  jobId: number;
  jobTitle: string;
  counterpartId: number;
  counterpartNickname: string;
  counterpartAvatarUrl: string | null;
  contactStatus: ContactStatus;
  resumeStatus: ResumeShareStatus;
  lastMessage: string;
  updatedAt: string;
  canSendMessage: boolean;
}

export interface SharedContacts {
  candidatePhone: string | null;
  candidateWechat: string | null;
  hrPhone: string | null;
  hrWechat: string | null;
}

export interface Conversation {
  id: number;
  status: ConversationStatus;
  counterpartId: number;
  counterpartRole: 'HR' | 'CANDIDATE';
  counterpartNickname: string;
  counterpartAvatarUrl: string | null;
  contactStatus: ContactStatus;
  contactRequestedBy: number | null;
  resumeStatus: ResumeShareStatus;
  resumeRequestedBy: number | null;
  sharedResumeFilename: string | null;
  actionsUnlocked: boolean;
  canSendMessage: boolean;
  actionMessage: string | null;
  job: HireUJob;
  counterpartResume: OnlineResume | null;
  contacts: SharedContacts | null;
  messages: ConversationMessage[];
}

export const hireuCommunicationApi = {
  list(signal?: AbortSignal) {
    return request.get<ConversationListItem[]>('/api/hireu/conversations', { signal });
  },
  get(id: number, afterMessageId?: number, signal?: AbortSignal) {
    return request.get<Conversation>(`/api/hireu/conversations/${id}`, { params: { afterMessageId }, signal });
  },
  startForJob(jobId: number) {
    return request.post<Conversation>(`/api/hireu/conversations/from-job/${jobId}`);
  },
  startForResume(candidateId: number, jobId: number) {
    return request.post<Conversation>(`/api/hireu/conversations/from-resume/${candidateId}`, { jobId });
  },
  send(id: number, content: string) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/messages`, { content });
  },
  requestContacts(id: number) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/contacts/request`);
  },
  respondContacts(id: number, accepted: boolean) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/contacts/respond`, { accepted });
  },
  requestResume(id: number) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/resume/request`);
  },
  respondResume(id: number, response: { accepted: false } | { accepted: true; resumeId: number }) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/resume/respond`, response);
  },
  shareResume(id: number, resumeId: number) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/resume/send`, { resumeId });
  },
  downloadResume(id: number) {
    return request.download(`/api/hireu/conversations/${id}/resume/file`);
  },
  markNotInterested(id: number) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/not-interested`);
  },
  confirmClose(id: number) {
    return request.post<Conversation>(`/api/hireu/conversations/${id}/confirm-close`);
  },
};
