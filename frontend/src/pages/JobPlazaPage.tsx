import { useEffect, useMemo, useState } from 'react';
import { LayoutGrid, PanelsLeftRight, Search } from 'lucide-react';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { hireuJobsApi, type HireUJob } from '../api/hireuJobs';
import { hireuCommunicationApi } from '../api/hireuCommunication';
import { getErrorMessage } from '../api/request';
import JobCard from '../components/hireu/JobCard';
import JobDetailContent from '../components/hireu/JobDetailContent';
import { ROUTES } from '../constants/routes';

export default function JobPlazaPage() {
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const location = useLocation();
  const query = params.get('q') ?? '';
  const skillTag = params.get('tag') ?? params.get('category') ?? '';
  const mode = params.get('mode') === 'grid' ? 'grid' : 'split';
  const [searchInput, setSearchInput] = useState(query);
  const [jobs, setJobs] = useState<HireUJob[]>([]);
  const [skillTags, setSkillTags] = useState<string[]>([]);
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [communicating, setCommunicating] = useState(false);

  useEffect(() => setSearchInput(query), [query]);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      if (searchInput.trim() === query) return;
      const next = new URLSearchParams(params);
      if (searchInput.trim()) next.set('q', searchInput.trim());
      else next.delete('q');
      setParams(next, { replace: true });
    }, 250);
    return () => window.clearTimeout(timer);
  }, [searchInput, query, params, setParams]);

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError('');
    void Promise.all([hireuJobsApi.search(query, skillTag), hireuJobsApi.skillTags()]).then(([results, values]) => {
      if (!active) return;
      setJobs(results);
      setSkillTags(values);
      setSelectedId(current => results.some(job => job.id === current) ? current : results[0]?.id ?? null);
    }).catch(reason => {
      if (active) setError(getErrorMessage(reason));
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [query, skillTag]);

  const selectedJob = useMemo(() => jobs.find(job => job.id === selectedId) ?? null, [jobs, selectedId]);

  function updateParams(values: { mode?: string; tag?: string }) {
    const next = new URLSearchParams(params);
    if (values.mode) next.set('mode', values.mode);
    if (values.tag !== undefined) {
      if (values.tag) next.set('tag', values.tag);
      else next.delete('tag');
      next.delete('category');
    }
    setParams(next, { replace: true });
  }

  function openDetail(job: HireUJob) {
    const from = `${location.pathname}${location.search}`;
    navigate(`${ROUTES.jobDetail(job.id)}?${params.toString()}`, { state: { from } });
  }

  async function startConversation(job: HireUJob) {
    setCommunicating(true);
    setError('');
    try {
      const conversation = await hireuCommunicationApi.startForJob(job.id);
      navigate(ROUTES.messageConversation(conversation.id));
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setCommunicating(false);
    }
  }

  return <section className="mx-auto max-w-7xl px-3 py-6 sm:px-2">
    <div className="flex flex-wrap items-center justify-between gap-4 border-b border-slate-200 pb-5 dark:border-slate-700">
      <div>
        <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">招聘广场</h1>
        <p className="mt-1 text-sm text-slate-500">浏览岗位并查看 HR 发布的信息</p>
      </div>
      <div className="inline-flex rounded-xl border border-slate-300 p-1 dark:border-slate-600" aria-label="岗位展现方式">
        <button type="button" title="左侧岗位列表，右侧显示详情" aria-label="列表加详情" aria-pressed={mode === 'split'}
          onClick={() => updateParams({ mode: 'split' })}
          className={`grid size-9 place-items-center rounded-lg ${mode === 'split' ? 'bg-primary-100 text-primary-800 dark:bg-primary-900 dark:text-primary-200' : 'text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800'}`}>
          <PanelsLeftRight className="size-[1.125rem]" />
        </button>
        <button type="button" title="多个岗位卡片" aria-label="多卡片" aria-pressed={mode === 'grid'}
          onClick={() => updateParams({ mode: 'grid' })}
          className={`grid size-9 place-items-center rounded-lg ${mode === 'grid' ? 'bg-primary-100 text-primary-800 dark:bg-primary-900 dark:text-primary-200' : 'text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800'}`}>
          <LayoutGrid className="size-[1.125rem]" />
        </button>
      </div>
    </div>

    <div className="mt-4 grid gap-3 rounded-xl border border-slate-100 bg-white p-3 shadow-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,13.75rem)] sm:p-4 dark:border-slate-700 dark:bg-slate-800">
      <label className="relative block">
        <Search className="absolute left-3 top-1/2 -translate-y-1/2 text-slate-400 size-[1.0625rem]" aria-hidden="true" />
        <input aria-label="搜索岗位" className="dark-input min-h-11 w-full rounded-lg pl-10" placeholder="搜索岗位名称或描述"
          value={searchInput} onChange={event => setSearchInput(event.target.value)} />
      </label>
      <select aria-label="技术标签" className="dark-input min-h-11 w-full min-w-0 rounded-lg px-3" value={skillTag}
        onChange={event => updateParams({ tag: event.target.value })}>
        <option value="">全部技术标签</option>
        {skillTags.map(item => <option key={item} value={item}>{item}</option>)}
      </select>
    </div>

    {error && <p className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
    {loading ? <p className="py-10 text-sm text-slate-500">正在加载岗位…</p>
      : jobs.length === 0 ? <p className="mt-4 rounded-xl border border-slate-100 bg-white p-10 text-center text-sm text-slate-500 shadow-sm dark:border-slate-700 dark:bg-slate-800 dark:text-slate-400">暂时没有符合条件的岗位。</p>
        : mode === 'split' ? <div className="grid gap-4 pt-4 lg:grid-cols-[minmax(18.75rem,0.82fr)_minmax(0,1.5fr)]">
          <div className="grid content-start gap-3 lg:max-h-[calc(100vh-14.375rem)] lg:overflow-y-auto lg:pr-1">
            {jobs.map(job => <JobCard key={job.id} job={job} selected={job.id === selectedId} onClick={() => {
              if (window.matchMedia('(max-width: 63.9375rem)').matches) openDetail(job);
              else setSelectedId(job.id);
            }} />)}
          </div>
          <div className="min-w-0 rounded-xl border border-slate-100 bg-white p-5 shadow-sm dark:border-slate-700 dark:bg-slate-900 lg:sticky lg:top-4 lg:max-h-[calc(100vh-14.375rem)] lg:overflow-y-auto">
            {selectedJob ? <JobDetailContent job={selectedJob} communicating={communicating} onCommunicate={() => void startConversation(selectedJob)} /> : <p className="text-sm text-slate-500">选择岗位查看详情。</p>}
          </div>
        </div> : <div className="grid gap-3 pt-4 sm:grid-cols-2 xl:grid-cols-3">
          {jobs.map(job => <JobCard key={job.id} job={job} onClick={() => openDetail(job)} />)}
        </div>}
  </section>;
}
