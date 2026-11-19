import { useEffect, useState } from 'react';
import { Navigate, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { hireuJobsApi, type HireUJob } from '../api/hireuJobs';
import { getErrorMessage } from '../api/request';
import JobDetailContent from '../components/hireu/JobDetailContent';

export default function JobDetailPage() {
  const { jobId } = useParams();
  const location = useLocation();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [job, setJob] = useState<HireUJob | null>(null);
  const [error, setError] = useState('');
  const id = Number(jobId);

  useEffect(() => {
    let active = true;
    if (!Number.isSafeInteger(id) || id <= 0) {
      setError('岗位不存在');
      return () => { active = false; };
    }
    void hireuJobsApi.detail(id).then(value => { if (active) setJob(value); })
      .catch(reason => { if (active) setError(getErrorMessage(reason)); });
    return () => { active = false; };
  }, [id]);

  function back() {
    const from = (location.state as { from?: string } | null)?.from;
    if (from?.startsWith('/jobs')) navigate(from);
    else navigate(`/jobs?${params.toString() || 'mode=grid'}`, { replace: true });
  }

  if (error === '岗位不存在') return <Navigate to="/jobs" replace />;
  return <section className="mx-auto max-w-4xl px-3 py-6 sm:px-2">
    {error ? <div role="alert" className="py-8 text-sm text-red-700 dark:text-red-300">{error}</div>
      : job ? <div className="rounded-xl border border-slate-100 bg-white p-5 shadow-sm dark:border-slate-700 dark:bg-slate-900"><JobDetailContent job={job} onBack={back} /></div>
        : <p className="py-8 text-sm text-slate-500">正在加载岗位…</p>}
  </section>;
}
