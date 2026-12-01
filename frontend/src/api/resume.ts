import { request } from './request';
import type { UploadResponse } from '../types/resume';

export interface ResumeFile {
  id: number;
  filename: string;
}

export const resumeApi = {
  listFiles(signal?: AbortSignal) {
    return request.get<ResumeFile[]>('/api/resumes/files', { signal });
  },

  /**
   * 上传简历并获取分析结果
   */
  async uploadAndAnalyze(file: File): Promise<UploadResponse> {
    const formData = new FormData();
    formData.append('file', file);
    return request.upload<UploadResponse>('/api/resumes/upload', formData);
  },

};
