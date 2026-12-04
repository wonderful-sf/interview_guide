import request from './request';

export type JobStatus = 'PUBLISHED' | 'CLOSED';
export type EmploymentType = 'FULL_TIME' | 'INTERNSHIP';
export type ExperienceLevel =
  | 'UNLIMITED'
  | 'FRESH_GRADUATE'
  | 'ONE_TO_THREE_YEARS'
  | 'THREE_TO_FIVE_YEARS'
  | 'FIVE_TO_TEN_YEARS'
  | 'OVER_TEN_YEARS';
export type EducationLevel =
  | 'UNLIMITED'
  | 'HIGH_SCHOOL_OR_TECHNICAL'
  | 'COLLEGE'
  | 'BACHELOR'
  | 'MASTER'
  | 'DOCTORATE';

export const employmentTypeLabels: Record<EmploymentType, string> = {
  FULL_TIME: '全职',
  INTERNSHIP: '实习',
};

export const experienceLevelLabels: Record<ExperienceLevel, string> = {
  UNLIMITED: '不限',
  FRESH_GRADUATE: '应届',
  ONE_TO_THREE_YEARS: '1-3年',
  THREE_TO_FIVE_YEARS: '3-5年',
  FIVE_TO_TEN_YEARS: '5-10年',
  OVER_TEN_YEARS: '10年以上',
};

export const educationLevelLabels: Record<EducationLevel, string> = {
  UNLIMITED: '不限',
  HIGH_SCHOOL_OR_TECHNICAL: '高中/中专',
  COLLEGE: '大专',
  BACHELOR: '本科',
  MASTER: '硕士',
  DOCTORATE: '博士',
};

export interface HireUJob {
  id: number;
  title: string;
  employmentType: EmploymentType;
  city: string;
  salaryNegotiable: boolean;
  salaryMin: number | null;
  salaryMax: number | null;
  experienceLevel: ExperienceLevel;
  educationLevel: EducationLevel;
  skillTags: string[];
  description: string;
  hrNickname: string;
  status: JobStatus;
  createdAt: string;
  updatedAt: string;
  /** 仅求职者视角有值：当前求职者是否已就该岗位发起过沟通。 */
  communicated?: boolean;
  conversationId?: number | null;
}

export interface JobInput {
  title: string;
  employmentType: EmploymentType;
  city: string;
  salaryNegotiable: boolean;
  salaryMin: number | null;
  salaryMax: number | null;
  experienceLevel: ExperienceLevel;
  educationLevel: EducationLevel;
  skillTags: string[];
  description: string;
}

export function formatMonthlySalary(job: Pick<HireUJob, 'salaryNegotiable' | 'salaryMin' | 'salaryMax'>) {
  if (job.salaryNegotiable || job.salaryMin === null || job.salaryMax === null) return '面议';
  const format = new Intl.NumberFormat('zh-CN', {
    style: 'currency',
    currency: 'CNY',
    minimumFractionDigits: 0,
    maximumFractionDigits: 2,
  });
  return `${format.format(job.salaryMin)}-${format.format(job.salaryMax)}/月`;
}

export const hireuJobsApi = {
  search(query: string, skillTag: string) {
    return request.get<HireUJob[]>('/api/jobs', {
      params: { q: query || undefined, tag: skillTag || undefined },
    });
  },
  skillTags() {
    return request.get<string[]>('/api/jobs/tags');
  },
  detail(id: number) {
    return request.get<HireUJob>(`/api/jobs/${id}`);
  },
  mine() {
    return request.get<HireUJob[]>('/api/hr/jobs');
  },
  create(input: JobInput) {
    return request.post<HireUJob>('/api/hr/jobs', input);
  },
  update(id: number, input: JobInput) {
    return request.put<HireUJob>(`/api/hr/jobs/${id}`, input);
  },
  setStatus(id: number, status: JobStatus) {
    return request.patch<HireUJob>(`/api/hr/jobs/${id}/status`, undefined, { params: { status } });
  },
  delete(id: number) {
    return request.delete<void>(`/api/hr/jobs/${id}`);
  },
};
