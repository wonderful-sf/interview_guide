// frontend/src/pages/InterviewSchedulePage.tsx

import React, { useState, useCallback } from 'react';
import { View } from 'react-big-calendar';
import dayjs from 'dayjs';
import { useInterviewSchedule } from '../hooks/useInterviewSchedule';
import { ScheduleHeader } from '../components/interviewschedule/ScheduleHeader';
import { ScheduleFilters } from '../components/interviewschedule/ScheduleFilters';
import { ScheduleCalendar } from '../components/interviewschedule/ScheduleCalendar';
import { ScheduleList } from '../components/interviewschedule/ScheduleList';
import { InterviewFormModal } from '../components/interviewschedule/InterviewFormModal';
import { CalendarErrorBoundary } from '../components/interviewschedule/CalendarErrorBoundary';
import ConfirmDialog from '../components/ConfirmDialog';
import type { InterviewSchedule, InterviewFormData, InterviewStatus } from '../types/interviewSchedule';

export const InterviewSchedulePage: React.FC = () => {
  const {
    interviews,
    loading,
    error,
    filters,
    fetchInterviews,
    createInterview,
    updateInterview,
    deleteInterview,
    updateStatus,
  } = useInterviewSchedule();

  const [view, setView] = useState<'day' | 'week' | 'month' | 'list'>('week');
  const [date, setDate] = useState(new Date());
  const [isModalOpen, setIsModalOpen] = useState(false);
  const [modalMode, setModalMode] = useState<'create' | 'edit'>('create');
  const [selectedInterview, setSelectedInterview] = useState<InterviewSchedule | null>(null);
  const [pendingChanges, setPendingChanges] = useState<Map<number, Date>>(new Map());
  const [isConfirmOpen, setIsConfirmOpen] = useState(false);
  const [isDeleteConfirmOpen, setIsDeleteConfirmOpen] = useState(false);
  const [interviewToDelete, setInterviewToDelete] = useState<number | null>(null);

  const handleAddClick = useCallback(() => {
    setModalMode('create');
    setSelectedInterview(null);
    setIsModalOpen(true);
  }, []);

  const handleEditClick = useCallback((interview: InterviewSchedule) => {
    setModalMode('edit');
    setSelectedInterview(interview);
    setIsModalOpen(true);
  }, []);

  const handleDeleteClick = useCallback((id: number) => {
    setInterviewToDelete(id);
    setIsDeleteConfirmOpen(true);
  }, []);

  const handleConfirmDelete = useCallback(async () => {
    if (interviewToDelete) {
      await deleteInterview(interviewToDelete);
      setInterviewToDelete(null);
    }
    setIsDeleteConfirmOpen(false);
  }, [interviewToDelete, deleteInterview]);

  const handleStatusChange = useCallback(async (id: number, status: InterviewStatus) => {
    await updateStatus(id, status);
  }, [updateStatus]);

  const handleEventDrop = useCallback(async (data: { event: any; start: Date | string; end: Date | string }) => {
    // Update interview time when dragged
    const interview = interviews.find(i => i.id === data.event.id);
    if (interview) {
      try {
        const startDate = typeof data.start === 'string' ? new Date(data.start) : data.start;
        await updateInterview(data.event.id, {
          companyName: interview.companyName,
          position: interview.position,
          interviewTime: dayjs(startDate).format('YYYY-MM-DDTHH:mm:ss'),
          interviewType: interview.interviewType,
          meetingLink: interview.meetingLink,
          roundNumber: interview.roundNumber,
          interviewer: interview.interviewer,
          notes: interview.notes,
        });
      } catch (error) {
        console.error('Failed to update interview time:', error);
        alert('更新面试时间失败，请重试');
      }
    }
  }, [interviews, updateInterview]);

  const handleEventResize = useCallback(async (data: { event: any; start: Date | string; end: Date | string }) => {
    // Update interview duration when resized
    const interview = interviews.find(i => i.id === data.event.id);
    if (interview) {
      try {
        const startDate = typeof data.start === 'string' ? new Date(data.start) : data.start;
        await updateInterview(data.event.id, {
          companyName: interview.companyName,
          position: interview.position,
          interviewTime: dayjs(startDate).format('YYYY-MM-DDTHH:mm:ss'),
          interviewType: interview.interviewType,
          meetingLink: interview.meetingLink,
          roundNumber: interview.roundNumber,
          interviewer: interview.interviewer,
          notes: interview.notes,
        });
      } catch (error) {
        console.error('Failed to update interview duration:', error);
        alert('更新面试时长失败，请重试');
      }
    }
  }, [interviews, updateInterview]);

  const handleFormSubmit = useCallback(async (data: InterviewFormData) => {
    if (modalMode === 'create') {
      await createInterview(data);
    } else if (selectedInterview) {
      await updateInterview(selectedInterview.id, data);
    }
    setIsModalOpen(false);
    setSelectedInterview(null);
  }, [modalMode, selectedInterview, createInterview, updateInterview]);

  // Event drop functionality removed - react-big-calendar doesn't support drag and drop in this version

  const handleConfirmChanges = useCallback(async () => {
    for (const [id, newTime] of pendingChanges) {
      const interview = interviews.find(i => i.id === id);
      if (interview) {
        await updateInterview(id, {
          companyName: interview.companyName,
          position: interview.position,
          interviewTime: dayjs(newTime).format('YYYY-MM-DDTHH:mm:ss'),
          interviewType: interview.interviewType,
          meetingLink: interview.meetingLink,
          roundNumber: interview.roundNumber,
          interviewer: interview.interviewer,
          notes: interview.notes,
        });
      }
    }
    setPendingChanges(new Map());
    setIsConfirmOpen(false);
  }, [pendingChanges, interviews, updateInterview]);

  const handleCancelChanges = useCallback(() => {
    setPendingChanges(new Map());
    setIsConfirmOpen(false);
  }, []);

  return (
    <div className="max-w-7xl mx-auto sm:p-6">
      <ScheduleHeader
        view={view}
        onViewChange={setView}
        date={date}
        onDateChange={setDate}
        onAddClick={handleAddClick}
      />

      <ScheduleFilters filters={filters} loading={loading}
        resultCount={interviews.length} onApply={fetchInterviews} />

      {loading ? (
        <div role="status" aria-label="正在加载日程" className="flex items-center justify-center min-h-[30vh]">
          <div className="w-10 h-10 border-3 border-slate-200 border-t-primary-500 rounded-full animate-spin" />
        </div>
      ) : error ? (
        <div role="alert" className="rounded-2xl border border-red-200 dark:border-red-900 p-8 text-center text-red-600 dark:text-red-400">
          <p>{error}</p>
          <button type="button" onClick={() => void fetchInterviews()} className="mt-3 underline">重试查询</button>
        </div>
      ) : interviews.length === 0 && (filters.status || filters.start || filters.end) ? (
        <div className="rounded-2xl border border-slate-200 dark:border-slate-700 bg-white/80 dark:bg-slate-900/80 p-12 text-center">
          <p className="font-medium text-slate-700 dark:text-slate-200">没有符合条件的日程</p>
          <p className="mt-2 text-sm text-slate-500 dark:text-slate-400">请调整筛选条件，或点击重置查看全部日程。</p>
        </div>
      ) : view === 'list' ? (
        <ScheduleList
          interviews={interviews}
          onEdit={handleEditClick}
          onDelete={handleDeleteClick}
          onStatusChange={handleStatusChange}
        />
      ) : (
        <CalendarErrorBoundary>
          <ScheduleCalendar
            interviews={interviews}
            onSelectEvent={handleEditClick}
            view={view as View}
            onViewChange={(v) => setView(v as 'day' | 'week' | 'month')}
            date={date}
            onDateChange={setDate}
            onEventDrop={handleEventDrop}
            onEventResize={handleEventResize}
          />
        </CalendarErrorBoundary>
      )}

      <InterviewFormModal
        isOpen={isModalOpen}
        onClose={() => {
          setIsModalOpen(false);
          setSelectedInterview(null);
        }}
        onSubmit={handleFormSubmit}
        onDelete={(id) => {
          setIsModalOpen(false);
          setSelectedInterview(null);
          handleDeleteClick(id);
        }}
        initialData={selectedInterview || undefined}
        mode={modalMode}
      />

      <ConfirmDialog
        open={isConfirmOpen}
        title="确认调整面试时间"
        message={`您调整了 ${pendingChanges.size} 个面试的时间,确认保存吗?`}
        onConfirm={handleConfirmChanges}
        onCancel={handleCancelChanges}
      />

      <ConfirmDialog
        open={isDeleteConfirmOpen}
        title="确认删除"
        message="确定要删除这个面试吗?此操作无法撤销。"
        onConfirm={handleConfirmDelete}
        onCancel={() => {
          setIsDeleteConfirmOpen(false);
          setInterviewToDelete(null);
        }}
      />
    </div>
  );
};

export default InterviewSchedulePage;
