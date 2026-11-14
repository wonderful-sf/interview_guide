// frontend/src/api/interviewSchedule.ts

import { request } from './request';
import type {
  InterviewSchedule,
  CreateInterviewRequest,
  ParseRequest,
  ParseResponse,
  InterviewStatus,
  InterviewScheduleFilters
} from '../types/interviewSchedule';

export const interviewScheduleApi = {
  parse: async (rawText: string): Promise<ParseResponse> => {
    const payload: ParseRequest = { rawText };
    return await request.post<ParseResponse>('/api/interview-schedule/parse', payload, {
      timeout: 180000, // 同步等待 AI 提取结果
    });
  },

  create: async (data: CreateInterviewRequest): Promise<InterviewSchedule> => {
    return await request.post<InterviewSchedule>('/api/interview-schedule', data);
  },

  getById: async (id: number): Promise<InterviewSchedule> => {
    return await request.get<InterviewSchedule>(`/api/interview-schedule/${id}`);
  },

  getAll: async (params?: InterviewScheduleFilters): Promise<InterviewSchedule[]> => {
    return await request.get<InterviewSchedule[]>('/api/interview-schedule', { params });
  },

  update: async (id: number, data: CreateInterviewRequest): Promise<InterviewSchedule> => {
    return await request.put<InterviewSchedule>(`/api/interview-schedule/${id}`, data);
  },

  delete: async (id: number): Promise<void> => {
    await request.delete(`/api/interview-schedule/${id}`);
  },

  updateStatus: async (id: number, status: InterviewStatus): Promise<InterviewSchedule> => {
    return await request.patch<InterviewSchedule>(`/api/interview-schedule/${id}/status`, null, {
      params: { status }
    });
  },
};
