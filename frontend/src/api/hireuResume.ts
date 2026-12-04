import request from './request';

export type ResumeGender = 'MALE' | 'FEMALE' | 'OTHER' | 'UNDISCLOSED';

export interface WorkExperience {
  company: string;
  position: string;
  startDate: string | null;
  endDate: string | null;
  current: boolean;
  description: string;
}

export interface ProjectExperience {
  name: string;
  role: string;
  startDate: string | null;
  endDate: string | null;
  technologies: string[];
  description: string;
}

export interface EducationExperience {
  school: string;
  major: string;
  degree: string;
  startDate: string | null;
  endDate: string | null;
}

export interface OnlineResume {
  id: number | null;
  candidateAccountId: number;
  nickname: string;
  avatarUrl: string | null;
  fullName: string | null;
  gender: ResumeGender | null;
  age: number | null;
  jobIntentions: string[];
  skillTags: string[];
  workExperiences: WorkExperience[];
  projectExperiences: ProjectExperience[];
  educationExperiences: EducationExperience[];
  isPublic: boolean;
  updatedAt: string | null;
  /** 仅 HR 视角有值：当前 HR 是否已与该候选人沟通过。 */
  communicated?: boolean;
  communicatedJobIds?: number[];
}

export type OnlineResumeInput = Omit<OnlineResume, 'id' | 'candidateAccountId' | 'nickname' | 'avatarUrl' | 'updatedAt'>;

export const resumeGenderLabels: Record<ResumeGender, string> = {
  MALE: '男',
  FEMALE: '女',
  OTHER: '其他',
  UNDISCLOSED: '不透露',
};

export const hireuResumeApi = {
  get() {
    return request.get<OnlineResume>('/api/candidate/resume');
  },
  save(input: OnlineResumeInput) {
    return request.put<OnlineResume>('/api/candidate/resume', input);
  },
  search(query: string, tag: string) {
    return request.get<OnlineResume[]>('/api/hr/resumes', {
      params: { q: query || undefined, tag: tag || undefined },
    });
  },
  detail(candidateId: number) {
    return request.get<OnlineResume>(`/api/hr/resumes/${candidateId}`);
  },
  exportPdf() {
    return request.download('/api/candidate/resume/export');
  },
};
