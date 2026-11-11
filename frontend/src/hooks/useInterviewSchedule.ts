// frontend/src/hooks/useInterviewSchedule.ts

import { useState, useEffect, useCallback, useRef } from 'react';
import { interviewScheduleApi } from '../api/interviewSchedule';
import type {
  InterviewSchedule,
  CreateInterviewRequest,
  InterviewStatus,
  InterviewScheduleFilters
} from '../types/interviewSchedule';

export function useInterviewSchedule() {
  const [interviews, setInterviews] = useState<InterviewSchedule[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [filters, setFilters] = useState<InterviewScheduleFilters>({});
  const filtersRef = useRef<InterviewScheduleFilters>({});
  const requestIdRef = useRef(0);

  const fetchInterviews = useCallback(async (params?: InterviewScheduleFilters) => {
    if (params !== undefined) {
      filtersRef.current = { ...params };
      setFilters(filtersRef.current);
    }
    const requestId = ++requestIdRef.current;
    setLoading(true);
    setError(null);
    try {
      const data = await interviewScheduleApi.getAll(filtersRef.current);
      // 较早发出的请求可能较晚返回，只有最新请求能更新页面。
      if (requestId === requestIdRef.current) {
        setInterviews(data);
      }
    } catch (err: unknown) {
      if (requestId === requestIdRef.current) {
        setError(err instanceof Error ? err.message : '获取面试列表失败');
        setInterviews([]);
      }
    } finally {
      if (requestId === requestIdRef.current) {
        setLoading(false);
      }
    }
  }, []);

  const createInterview = async (data: CreateInterviewRequest): Promise<InterviewSchedule> => {
    const newInterview = await interviewScheduleApi.create(data);
    await fetchInterviews();
    return newInterview;
  };

  const updateInterview = async (id: number, data: CreateInterviewRequest): Promise<InterviewSchedule> => {
    const updated = await interviewScheduleApi.update(id, data);
    await fetchInterviews();
    return updated;
  };

  const deleteInterview = async (id: number): Promise<void> => {
    await interviewScheduleApi.delete(id);
    await fetchInterviews();
  };

  const updateStatus = async (id: number, status: InterviewStatus): Promise<InterviewSchedule> => {
    const updated = await interviewScheduleApi.updateStatus(id, status);
    await fetchInterviews();
    return updated;
  };

  useEffect(() => {
    void fetchInterviews();
    return () => {
      requestIdRef.current += 1;
    };
  }, [fetchInterviews]);

  return {
    interviews,
    loading,
    error,
    filters,
    fetchInterviews,
    createInterview,
    updateInterview,
    deleteInterview,
    updateStatus,
  };
}
