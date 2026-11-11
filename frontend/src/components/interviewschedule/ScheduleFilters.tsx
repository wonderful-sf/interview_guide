import React, { useState } from 'react';
import { Filter, RotateCcw, Search } from 'lucide-react';
import type { InterviewScheduleFilters, InterviewStatus } from '../../types/interviewSchedule';

interface ScheduleFiltersProps {
  filters: InterviewScheduleFilters;
  loading: boolean;
  resultCount: number;
  onApply: (filters: InterviewScheduleFilters) => Promise<void>;
}

export const ScheduleFilters: React.FC<ScheduleFiltersProps> = ({
  filters, loading, resultCount, onApply,
}) => {
  const [status, setStatus] = useState<InterviewStatus | ''>('');
  const [start, setStart] = useState('');
  const [end, setEnd] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const hasFilters = Boolean(filters.status || filters.start || filters.end);
  const inputClass = 'w-full min-w-0 rounded-xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900 px-3 py-2.5 text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-primary-500';

  const handleSubmit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (start && end && new Date(start).getTime() > new Date(end).getTime()) {
      setValidationError('开始时间不能晚于结束时间');
      return;
    }
    setValidationError(null);
    void onApply({
      ...(status ? { status } : {}),
      ...(start ? { start } : {}),
      ...(end ? { end } : {}),
    });
  };

  const handleReset = () => {
    setStatus('');
    setStart('');
    setEnd('');
    setValidationError(null);
    void onApply({});
  };

  return (
    <form onSubmit={handleSubmit} aria-label="日程筛选"
      className="mb-6 rounded-2xl border border-slate-200/50 dark:border-slate-700/50 bg-white/80 dark:bg-slate-900/80 p-3 sm:p-5 shadow-sm">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <h3 className="flex items-center gap-2 font-semibold text-slate-900 dark:text-white">
          <Filter className="h-4 w-4 text-primary-500" aria-hidden="true" />筛选日程
        </h3>
        <span aria-live="polite" className="text-sm text-slate-500 dark:text-slate-400">
          {loading ? '正在查询…' : `${hasFilters ? '筛选结果' : '全部日程'}：${resultCount} 条`}
        </span>
      </div>
      <div className="grid grid-cols-1 items-end gap-4 md:grid-cols-2 xl:grid-cols-[1fr_1.4fr_1.4fr_auto]">
        <label className="min-w-0 space-y-2 text-sm font-medium text-slate-700 dark:text-slate-300">
          <span>面试状态</span>
          <select value={status} onChange={event => setStatus(event.target.value as InterviewStatus | '')} className={inputClass}>
            <option value="">全部状态</option>
            <option value="PENDING">待面试</option>
            <option value="COMPLETED">已完成</option>
            <option value="CANCELLED">已取消</option>
            <option value="RESCHEDULED">已改期</option>
          </select>
        </label>
        <label className="min-w-0 space-y-2 text-sm font-medium text-slate-700 dark:text-slate-300">
          <span>开始时间</span>
          <input type="datetime-local" step="1" value={start} onChange={event => setStart(event.target.value)} className={inputClass} />
        </label>
        <label className="min-w-0 space-y-2 text-sm font-medium text-slate-700 dark:text-slate-300">
          <span>结束时间</span>
          <input type="datetime-local" step="1" value={end} onChange={event => setEnd(event.target.value)} className={inputClass} />
        </label>
        <div className="flex gap-2">
          <button type="submit" disabled={loading}
            className="flex items-center justify-center gap-2 rounded-xl bg-primary-600 px-4 py-2.5 text-sm font-medium text-white transition-colors hover:bg-primary-700 disabled:opacity-50">
            <Search className="h-4 w-4" aria-hidden="true" />查询
          </button>
          <button type="button" onClick={handleReset}
            className="flex items-center justify-center gap-2 rounded-xl border border-slate-200 dark:border-slate-700 px-4 py-2.5 text-sm font-medium text-slate-700 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-slate-800">
            <RotateCcw className="h-4 w-4" aria-hidden="true" />重置
          </button>
        </div>
      </div>
      {validationError && <p role="alert" className="mt-3 text-sm text-red-600 dark:text-red-400">{validationError}</p>}
      <p className="mt-3 text-xs text-slate-500 dark:text-slate-400">按面试时间筛选，可只填开始或结束时间；范围包含两个时间边界。</p>
    </form>
  );
};
