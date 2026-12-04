import { useEffect, useMemo, useState } from 'react';
import { BriefcaseBusiness, CheckCircle2, Search, UserRound } from 'lucide-react';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { hireuResumeApi, resumeGenderLabels, type OnlineResume } from '../api/hireuResume';
import { hireuJobsApi, type HireUJob } from '../api/hireuJobs';
import { hireuCommunicationApi } from '../api/hireuCommunication';
import { getErrorMessage } from '../api/request';
import Modal from '../components/Modal';
import { ROUTES } from '../constants/routes';

const communicatedBadge = 'inline-flex shrink-0 items-center gap-1 rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-700 dark:bg-emerald-950 dark:text-emerald-300';

export default function HrResumePlazaPage() {
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const focusCandidateId = Number(params.get('candidate')) || 0;
  const [resumes, setResumes] = useState<OnlineResume[]>([]);
  const [jobs, setJobs] = useState<HireUJob[]>([]);
  const [selectedCandidateId, setSelectedCandidateId] = useState<number | null>(null);
  const [query, setQuery] = useState('');
  const [tag, setTag] = useState('');
  const [jobId, setJobId] = useState('');
  const [showStart, setShowStart] = useState(false);
  const [loading, setLoading] = useState(true);
  const [starting, setStarting] = useState(false);
  const [error, setError] = useState('');

  async function load() {
    setLoading(true);
    setError('');
    try {
      const [results, ownJobs] = await Promise.all([
        hireuResumeApi.search(query, tag),
        hireuJobsApi.mine(),
      ]);
      setResumes(results);
      setJobs(ownJobs.filter(job => job.status === 'PUBLISHED'));
      setSelectedCandidateId(current => {
        // 助手卡片跳转过来时优先定位指定候选人，找不到再退回当前或第一个。
        if (focusCandidateId && results.some(item => item.candidateAccountId === focusCandidateId)) {
          return focusCandidateId;
        }
        return results.some(item => item.candidateAccountId === current)
          ? current : results[0]?.candidateAccountId ?? null;
      });
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => { void load(); }, [tag, focusCandidateId]);

  const selected = useMemo(() => resumes.find(item => item.candidateAccountId === selectedCandidateId) ?? null,
    [resumes, selectedCandidateId]);
  const tags = useMemo(() => [...new Set(resumes.flatMap(item => [...item.jobIntentions, ...item.skillTags]))].sort(), [resumes]);
  const publishedJobs = jobs;

  async function startConversation() {
    if (!selected || !jobId) return;
    setStarting(true);
    setError('');
    try {
      const conversation = await hireuCommunicationApi.startForResume(selected.candidateAccountId, Number(jobId));
      navigate(ROUTES.messageConversation(conversation.id));
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setStarting(false);
    }
  }

  function dateRange(start: string | null, end: string | null, current?: boolean) {
    const left = start?.slice(0, 7) ?? '';
    const right = current ? '至今' : end?.slice(0, 7) ?? '';
    return [left, right].filter(Boolean).join(' - ');
  }

  return <section className="mx-auto max-w-7xl px-3 py-6 sm:px-2">
    <div className="flex flex-wrap items-center justify-between gap-4 border-b border-slate-200 pb-5 dark:border-slate-700">
      <div>
        <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">简历广场</h1>
        <p className="mt-1 text-sm text-slate-500 dark:text-slate-400">浏览求职者公开的在线简历</p>
      </div>
      <Link to={ROUTES.hrJobs} className="inline-flex min-h-9 items-center gap-2 rounded-lg px-3 text-sm font-medium text-slate-600 hover:bg-white dark:text-slate-300 dark:hover:bg-slate-800">
        <BriefcaseBusiness className="size-[1rem]" aria-hidden="true" />岗位管理
      </Link>
    </div>

    <form className="mt-4 grid grid-cols-1 gap-3 rounded-xl border border-slate-100 bg-white p-3 shadow-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,15rem)_auto] sm:p-4 dark:border-slate-700 dark:bg-slate-900"
      onSubmit={event => { event.preventDefault(); void load(); }}>
      <label className="relative block">
        <Search className="absolute left-3 top-1/2 -translate-y-1/2 text-slate-400 size-[1.0625rem]" aria-hidden="true" />
        <input aria-label="搜索在线简历" className="dark-input min-h-11 w-full rounded-lg pl-10" placeholder="搜索姓名、求职意向或经历"
          value={query} onChange={event => setQuery(event.target.value)} />
      </label>
      <select aria-label="求职意向或技能标签" className="dark-input min-h-11 min-w-0 w-full rounded-lg px-3" value={tag} onChange={event => setTag(event.target.value)}>
        <option value="">全部意向和技能</option>
        {tags.map(item => <option value={item} key={item}>{item}</option>)}
      </select>
      <button type="submit" className="inline-flex min-h-11 items-center justify-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700">
        <Search className="size-[1rem]" aria-hidden="true" />筛选简历
      </button>
    </form>

    {error && <p className="mt-4 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
    {loading ? <p className="py-10 text-sm text-slate-500">正在加载在线简历…</p>
      : resumes.length === 0 ? <p className="mt-4 rounded-xl border border-slate-100 bg-white p-10 text-center text-sm text-slate-500 shadow-sm dark:border-slate-700 dark:bg-slate-900">没有符合条件的在线简历。</p>
        : <div className="grid grid-cols-1 gap-4 pt-4 lg:grid-cols-[minmax(0,0.84fr)_minmax(0,1.5fr)]">
          <div className="grid min-w-0 grid-cols-1 content-start gap-3 lg:max-h-[calc(100vh-14.6875rem)] lg:overflow-y-auto lg:pr-1">
            {resumes.map(resume => <button key={resume.candidateAccountId} type="button"
              aria-pressed={selectedCandidateId === resume.candidateAccountId}
              onClick={() => setSelectedCandidateId(resume.candidateAccountId)}
              className={`w-full rounded-xl border bg-white p-4 text-left shadow-sm transition-colors dark:bg-slate-900 ${selectedCandidateId === resume.candidateAccountId ? 'border-primary-400 ring-1 ring-primary-200 dark:border-primary-500 dark:ring-primary-900' : 'border-slate-100 hover:border-slate-300 dark:border-slate-700 dark:hover:border-slate-500'}`}>
              <div className="flex items-start gap-3">
                <span className="grid size-11 shrink-0 place-items-center rounded-full bg-teal-600 text-sm font-semibold text-white">
                  {resume.fullName?.slice(0, 1) || resume.nickname.slice(0, 1) || <UserRound className="size-[1.125rem]" />}
                </span>
                <span className="min-w-0 flex-1">
                  <span className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
                    <span className="truncate font-semibold text-slate-900 dark:text-slate-50">{resume.fullName || resume.nickname}</span>
                    <span className="text-xs text-slate-500">{resume.gender ? resumeGenderLabels[resume.gender] : ''}{resume.age ? ` · ${resume.age}岁` : ''}</span>
                    {resume.communicated && <span className={communicatedBadge}><CheckCircle2 className="size-[0.75rem]" aria-hidden="true" />已沟通</span>}
                  </span>
                  <span className="mt-2 flex flex-wrap gap-1.5">
                    {resume.jobIntentions.slice(0, 4).map(item => <span key={item} className="max-w-full rounded-full bg-primary-50 px-2 py-1 text-xs text-primary-800 [overflow-wrap:anywhere] dark:bg-primary-950 dark:text-primary-200">{item}</span>)}
                  </span>
                  <span className="mt-2 block truncate text-sm text-slate-500">{resume.skillTags.slice(0, 4).join(' · ') || '暂未填写技能标签'}</span>
                </span>
              </div>
            </button>)}
          </div>

          {selected && <article className="min-w-0 rounded-xl border border-slate-100 bg-white p-5 shadow-sm [overflow-wrap:anywhere] dark:border-slate-700 dark:bg-slate-900 sm:p-6">
            <header className="flex flex-wrap items-start justify-between gap-4 border-b border-slate-200 pb-5 dark:border-slate-700">
              <div className="flex min-w-0 items-center gap-3">
                <span className="grid size-12 shrink-0 place-items-center rounded-full bg-teal-600 text-base font-semibold text-white">
                  {selected.fullName?.slice(0, 1) || selected.nickname.slice(0, 1)}
                </span>
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-2">
                    <h2 className="break-words text-xl font-semibold text-slate-900 dark:text-slate-50">{selected.fullName || selected.nickname}</h2>
                    {selected.communicated && <span className={communicatedBadge}><CheckCircle2 className="size-[0.75rem]" aria-hidden="true" />已沟通</span>}
                  </div>
                  <p className="mt-1 text-sm text-slate-500">{selected.gender ? resumeGenderLabels[selected.gender] : '性别未填写'}{selected.age ? ` · ${selected.age}岁` : ''}</p>
                  {selected.communicatedJobIds && selected.communicatedJobIds.length > 0 && (
                    <p className="mt-1 text-xs text-slate-500 dark:text-slate-400">
                      已沟通过 {selected.communicatedJobIds.length} 个岗位
                    </p>
                  )}
                </div>
              </div>
              <button type="button" disabled={publishedJobs.length === 0} onClick={() => {
                setJobId(current => current || String(publishedJobs[0]?.id ?? ''));
                setShowStart(true);
              }} className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:cursor-not-allowed disabled:opacity-50">
                <BriefcaseBusiness className="size-[1rem]" aria-hidden="true" />立即沟通
              </button>
            </header>

            <div className="grid gap-5 pt-5">
              <section>
                <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">求职意向</h3>
                <ul className="mt-3 flex flex-wrap gap-2">{selected.jobIntentions.map(item => <li key={item} className="max-w-full list-none rounded-full bg-primary-50 px-2.5 py-1.5 text-sm text-primary-800 dark:bg-primary-950 dark:text-primary-200">{item}</li>)}</ul>
              </section>
              <section>
                <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">技能标签</h3>
                <ul className="mt-3 flex flex-wrap gap-2">{selected.skillTags.length > 0 ? selected.skillTags.map(item => <li key={item} className="max-w-full list-none rounded-full bg-slate-100 px-2.5 py-1.5 text-sm text-slate-700 dark:bg-slate-800 dark:text-slate-200">{item}</li>) : <li className="list-none text-sm text-slate-500">暂未填写</li>}</ul>
              </section>
              <section>
                <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">工作经历</h3>
                <div className="mt-3 grid gap-3">{selected.workExperiences.length > 0 ? selected.workExperiences.map((item, index) => <div key={index} className="border-l-2 border-slate-200 pl-4 dark:border-slate-700">
                  <div className="flex flex-wrap justify-between gap-2"><h4 className="text-sm font-medium text-slate-900 dark:text-slate-100">{item.position} · {item.company}</h4><span className="text-xs text-slate-500">{dateRange(item.startDate, item.endDate, item.current)}</span></div>
                  <p className="mt-2 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p>
                </div>) : <p className="text-sm text-slate-500">暂未填写</p>}</div>
              </section>
              <section>
                <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">项目经历</h3>
                <div className="mt-3 grid gap-3">{selected.projectExperiences.length > 0 ? selected.projectExperiences.map((item, index) => <div key={index} className="border-l-2 border-slate-200 pl-4 dark:border-slate-700">
                  <div className="flex flex-wrap justify-between gap-2"><h4 className="text-sm font-medium text-slate-900 dark:text-slate-100">{item.name}{item.role ? ` · ${item.role}` : ''}</h4><span className="text-xs text-slate-500">{dateRange(item.startDate, item.endDate)}</span></div>
                  {item.technologies.length > 0 && <p className="mt-1 text-sm text-slate-500">{item.technologies.join(' · ')}</p>}
                  <p className="mt-2 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p>
                </div>) : <p className="text-sm text-slate-500">暂未填写</p>}</div>
              </section>
              <section>
                <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">教育经历</h3>
                <div className="mt-3 grid gap-3">{selected.educationExperiences.length > 0 ? selected.educationExperiences.map((item, index) => <div key={index} className="flex flex-wrap justify-between gap-2 border-l-2 border-slate-200 pl-4 dark:border-slate-700">
                  <div><h4 className="text-sm font-medium text-slate-900 dark:text-slate-100">{item.school}</h4><p className="mt-1 text-sm text-slate-500">{[item.major, item.degree].filter(Boolean).join(' · ')}</p></div>
                  <span className="text-xs text-slate-500">{dateRange(item.startDate, item.endDate)}</span>
                </div>) : <p className="text-sm text-slate-500">暂未填写</p>}</div>
              </section>
            </div>
          </article>}
        </div>}

    <Modal open={showStart} title="选择沟通岗位" onClose={() => setShowStart(false)} busy={starting}>
      {publishedJobs.length === 0 ? <div className="grid gap-4">
        <p className="text-sm text-slate-600 dark:text-slate-300">当前没有公开岗位，发布岗位后才能发起沟通。</p>
        <Link to={ROUTES.hrJobs} className="inline-flex min-h-10 items-center justify-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white">前往岗位管理</Link>
      </div> : <form className="grid gap-4" onSubmit={event => { event.preventDefault(); void startConversation(); }}>
        <label className="grid min-w-0 grid-cols-1 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">沟通岗位
          <select className="dark-input min-h-11 min-w-0 rounded-lg px-3" value={jobId} onChange={event => setJobId(event.target.value)}>
            {publishedJobs.map(job => <option key={job.id} value={job.id}>{job.title} · {job.city}</option>)}
          </select>
        </label>
        <p className="text-sm text-slate-500">将发送个人中心设置的招呼语。</p>
        {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
        <div className="flex justify-end gap-2 border-t border-slate-200 pt-4 dark:border-slate-700">
          <button type="button" onClick={() => setShowStart(false)} className="min-h-10 rounded-lg px-3 text-sm text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-700">取消</button>
          <button type="submit" disabled={starting || !jobId} className="min-h-10 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50">{starting ? '正在发送' : '发送招呼'}</button>
        </div>
      </form>}
    </Modal>
  </section>;
}
