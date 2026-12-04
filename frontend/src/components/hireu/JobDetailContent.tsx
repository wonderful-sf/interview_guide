import { ArrowLeft, BriefcaseBusiness, CheckCircle2, GraduationCap, MapPin, UserRound } from 'lucide-react';
import { Link } from 'react-router-dom';
import {
  educationLevelLabels,
  employmentTypeLabels,
  experienceLevelLabels,
  formatMonthlySalary,
  type HireUJob,
} from '../../api/hireuJobs';
import { ROUTES } from '../../constants/routes';

export default function JobDetailContent({ job, onBack, onCommunicate, communicating = false }: {
  job: HireUJob;
  onBack?: () => void;
  onCommunicate?: () => void;
  communicating?: boolean;
}) {
  return <article className="min-w-0">
    {onBack && <button type="button" onClick={onBack}
      className="mb-4 inline-flex min-h-10 items-center gap-2 rounded-lg px-2 text-sm font-medium text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-800">
      <ArrowLeft className="size-[1.0625rem]" aria-hidden="true" />返回招聘广场
    </button>}
    <header className="border-b border-slate-200 pb-5 dark:border-slate-700">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <h1 className="text-xl font-semibold leading-snug text-slate-900 dark:text-slate-50">{job.title}</h1>
            {job.communicated && (
              <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-700 dark:bg-emerald-950 dark:text-emerald-300">
                <CheckCircle2 className="size-[0.875rem]" aria-hidden="true" />已沟通
              </span>
            )}
          </div>
          <p className="mt-2 text-lg font-semibold text-rose-600 dark:text-rose-400">{formatMonthlySalary(job)}</p>
        </div>
        <div className="flex shrink-0 flex-wrap items-center gap-2">
          {job.conversationId != null && (
            <Link to={ROUTES.messageConversation(job.conversationId)}
              className="inline-flex min-h-10 items-center rounded-lg border border-slate-300 px-4 text-sm font-medium text-slate-700 hover:bg-slate-100 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">
              继续沟通
            </Link>
          )}
          <button type="button" onClick={onCommunicate} disabled={!onCommunicate || communicating}
            className="min-h-10 rounded-lg bg-primary-600 px-5 text-sm font-semibold text-white hover:bg-primary-700 disabled:cursor-not-allowed disabled:opacity-60">
            {communicating ? '正在发起' : '立即沟通'}
          </button>
        </div>
      </div>
      <div className="mt-4 flex flex-wrap gap-x-5 gap-y-2 text-sm text-slate-600 dark:text-slate-300">
        <span className="inline-flex items-center gap-1.5"><BriefcaseBusiness className="size-[1rem]" />{employmentTypeLabels[job.employmentType]}</span>
        <span className="inline-flex items-center gap-1.5"><MapPin className="size-[1rem]" />{job.city}</span>
        <span className="inline-flex items-center gap-1.5"><BriefcaseBusiness className="size-[1rem]" />{experienceLevelLabels[job.experienceLevel]}</span>
        <span className="inline-flex items-center gap-1.5"><GraduationCap className="size-[1rem]" />{educationLevelLabels[job.educationLevel]}</span>
      </div>
      <div className="mt-4 inline-flex items-center gap-2 text-sm text-slate-700 dark:text-slate-200">
        <UserRound className="size-[1.0625rem]" aria-hidden="true" />HR：{job.hrNickname}
      </div>
    </header>
    {job.skillTags.length > 0 && <section className="border-b border-slate-200 py-5 dark:border-slate-700">
      <h2 className="font-semibold text-slate-900 dark:text-slate-50">技术标签</h2>
      <ul className="mt-3 flex flex-wrap gap-2" aria-label="岗位技术标签">
        {job.skillTags.map(tag => <li key={tag} className="list-none rounded-full bg-primary-50 px-2.5 py-1.5 text-sm text-primary-800 dark:bg-primary-950 dark:text-primary-200">{tag}</li>)}
      </ul>
    </section>}
    <section className="pt-5">
      <h2 className="font-semibold text-slate-900 dark:text-slate-50">岗位描述</h2>
      <div className="mt-4 whitespace-pre-wrap break-words text-sm leading-7 text-slate-700 dark:text-slate-300">{job.description}</div>
    </section>
  </article>;
}
