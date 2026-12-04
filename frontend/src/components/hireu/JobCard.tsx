import { CheckCircle2, MapPin, UserRound } from 'lucide-react';
import { employmentTypeLabels, formatMonthlySalary, type HireUJob } from '../../api/hireuJobs';

export default function JobCard({ job, selected = false, onClick }: {
  job: HireUJob; selected?: boolean; onClick: () => void;
}) {
  return <button type="button" aria-pressed={selected} onClick={onClick}
    className={`w-full min-w-0 rounded-xl border p-4 text-left shadow-sm transition-colors ${selected
      ? 'border-primary-600 bg-primary-50 dark:border-primary-400 dark:bg-primary-950/40'
      : 'border-slate-200 bg-white hover:border-primary-300 hover:bg-slate-50 dark:border-slate-700 dark:bg-slate-900 dark:hover:border-primary-700 dark:hover:bg-slate-800'}`}>
    <div className="flex min-w-0 items-start justify-between gap-3">
      <h2 className="min-w-0 truncate font-semibold text-slate-900 dark:text-slate-50">{job.title}</h2>
      <span className="shrink-0 font-semibold text-rose-600 dark:text-rose-400">{formatMonthlySalary(job)}</span>
    </div>
    <p className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-slate-500">
      <span>{employmentTypeLabels[job.employmentType]}</span>
      <span>{job.city}</span>
      {job.communicated && (
        <span className="inline-flex items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 font-medium text-emerald-700 dark:bg-emerald-950 dark:text-emerald-300">
          <CheckCircle2 className="size-[0.75rem]" aria-hidden="true" />已沟通
        </span>
      )}
    </p>
    {job.skillTags.length > 0 && <ul className="mt-3 flex flex-wrap gap-1.5" aria-label="岗位技术标签">
      {job.skillTags.slice(0, 5).map(tag => <li key={tag} className="max-w-full list-none truncate rounded-full bg-slate-100 px-2 py-1 text-xs text-slate-600 dark:bg-slate-800 dark:text-slate-300">{tag}</li>)}
      {job.skillTags.length > 5 && <li className="list-none px-1 py-1 text-xs text-slate-500">+{job.skillTags.length - 5}</li>}
    </ul>}
    <div className="mt-4 flex min-w-0 items-center justify-between gap-3 border-t border-slate-100 pt-3 text-xs text-slate-500 dark:border-slate-800">
      <span className="flex min-w-0 items-center gap-1.5 truncate"><UserRound className="size-[0.875rem]" aria-hidden="true" />{job.hrNickname}</span>
      <span className="flex shrink-0 items-center gap-1.5"><MapPin className="size-[0.875rem]" aria-hidden="true" />{job.city}</span>
    </div>
  </button>;
}
