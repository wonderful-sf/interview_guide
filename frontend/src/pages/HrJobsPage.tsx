import { useEffect, useState, type FormEvent } from 'react';
import { BriefcaseBusiness, CircleX, Pencil, Plus, RotateCcw, Save, Trash2, X } from 'lucide-react';
import {
  educationLevelLabels,
  employmentTypeLabels,
  experienceLevelLabels,
  formatMonthlySalary,
  hireuJobsApi,
  type EducationLevel,
  type EmploymentType,
  type ExperienceLevel,
  type HireUJob,
  type JobInput,
} from '../api/hireuJobs';
import { getErrorMessage } from '../api/request';
import ConfirmDialog from '../components/ConfirmDialog';
import Modal from '../components/Modal';
import StatusBadge from '../components/hireu/StatusBadge';

const emptyJob: JobInput = {
  title: '',
  employmentType: 'FULL_TIME',
  city: '',
  salaryNegotiable: false,
  salaryMin: null,
  salaryMax: null,
  experienceLevel: 'UNLIMITED',
  educationLevel: 'UNLIMITED',
  skillTags: [],
  description: '',
};

export default function HrJobsPage() {
  const [jobs, setJobs] = useState<HireUJob[]>([]);
  const [form, setForm] = useState<JobInput>(emptyJob);
  const [tagDraft, setTagDraft] = useState('');
  const [editingId, setEditingId] = useState<number | null>(null);
  const [showForm, setShowForm] = useState(false);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [pendingDelete, setPendingDelete] = useState<HireUJob | null>(null);
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');

  async function loadJobs() {
    setLoading(true);
    try {
      setJobs(await hireuJobsApi.mine());
      setError('');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => { void loadJobs(); }, []);

  function startCreate() {
    setEditingId(null);
    setForm(emptyJob);
    setTagDraft('');
    setFormError('');
    setShowForm(true);
    setError('');
  }

  function startEdit(job: HireUJob) {
    setEditingId(job.id);
    setForm({
      title: job.title,
      employmentType: job.employmentType,
      city: job.city,
      salaryNegotiable: job.salaryNegotiable,
      salaryMin: job.salaryMin,
      salaryMax: job.salaryMax,
      experienceLevel: job.experienceLevel,
      educationLevel: job.educationLevel,
      skillTags: job.skillTags,
      description: job.description,
    });
    setTagDraft('');
    setFormError('');
    setShowForm(true);
    setError('');
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const pendingTags = tagDraft.split(/[,，]/).map(tag => tag.trim()).filter(Boolean);
    const tags = new Map(form.skillTags.map(tag => [tag.toLowerCase(), tag]));
    for (const tag of pendingTags) {
      if (tag.length <= 40 && tags.size < 20) tags.set(tag.toLowerCase(), tag);
    }
    const submittedForm = { ...form, skillTags: [...tags.values()] };
    setForm(submittedForm);
    setTagDraft('');
    setSaving(true);
    setFormError('');
    setNotice('');
    try {
      if (editingId === null) {
        await hireuJobsApi.create(submittedForm);
        setNotice('岗位已发布');
      } else {
        await hireuJobsApi.update(editingId, submittedForm);
      }
      setShowForm(false);
      setForm(emptyJob);
      setTagDraft('');
      setEditingId(null);
      await loadJobs();
    } catch (reason) {
      setFormError(getErrorMessage(reason));
    } finally {
      setSaving(false);
    }
  }

  async function toggleStatus(job: HireUJob) {
    setBusyId(job.id);
    setError('');
    setNotice('');
    try {
      const updated = await hireuJobsApi.setStatus(
        job.id,
        job.status === 'PUBLISHED' ? 'CLOSED' : 'PUBLISHED',
      );
      setJobs(current => current.map(item => item.id === updated.id ? updated : item));
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusyId(null);
    }
  }

  async function deleteJob() {
    if (!pendingDelete) return;
    setDeleting(true);
    setError('');
    try {
      await hireuJobsApi.delete(pendingDelete.id);
      setJobs(current => current.filter(job => job.id !== pendingDelete.id));
      setNotice('岗位已删除');
      setPendingDelete(null);
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setDeleting(false);
    }
  }

  function update<K extends keyof JobInput>(key: K, value: JobInput[K]) {
    setForm(current => ({ ...current, [key]: value }));
  }

  function addTags(value = tagDraft) {
    const incoming = value.split(/[,，]/).map(tag => tag.trim()).filter(Boolean);
    if (incoming.length > 0) {
      setForm(current => {
        const tags = new Map(current.skillTags.map(tag => [tag.toLocaleLowerCase(), tag]));
        for (const tag of incoming) {
          if (tag.length <= 40 && tags.size < 20) tags.set(tag.toLocaleLowerCase(), tag);
        }
        return { ...current, skillTags: [...tags.values()] };
      });
    }
    setTagDraft('');
  }

  return (
    <section className="mx-auto max-w-5xl px-3 py-8 sm:px-2">
      <div className="flex flex-wrap items-center justify-between gap-4 border-b border-slate-200 pb-5 dark:border-slate-700">
        <div>
          <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">岗位管理</h1>
          <p className="mt-2 text-sm text-slate-600 dark:text-slate-300">发布和维护你发布的岗位。</p>
        </div>
        <button type="button" onClick={startCreate}
          className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700">
          <Plus className="size-[1.0625rem]" aria-hidden="true" />发布岗位
        </button>
      </div>

      {error && <p className="mt-5 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
      {notice && <p className="mt-5 rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}

      {loading ? <p className="py-8 text-sm text-slate-500">正在加载岗位…</p> : jobs.length === 0 ?
        <p className="py-8 text-sm text-slate-500">还没有发布岗位。</p> :
        <div className="grid gap-3 pt-5">
          {jobs.map(job => (
            <article key={job.id} className="grid min-w-0 gap-4 rounded-xl border border-slate-100 bg-white p-4 shadow-sm sm:p-5 md:grid-cols-[minmax(0,1fr)_auto] md:items-center dark:border-slate-700 dark:bg-slate-800">
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <h2 className="break-words font-semibold text-slate-900 dark:text-slate-50">{job.title}</h2>
                  <span className="rounded-full bg-slate-100 px-2 py-1 text-xs text-slate-600 dark:bg-slate-700 dark:text-slate-200">
                    {employmentTypeLabels[job.employmentType]}
                  </span>
                  <span className="text-sm font-semibold text-rose-600 dark:text-rose-400">{formatMonthlySalary(job)}</span>
                </div>
                <p className="mt-2 break-words text-sm text-slate-600 dark:text-slate-300">{job.city}</p>
                <p className="mt-1 text-xs text-slate-500 dark:text-slate-400">
                  {experienceLevelLabels[job.experienceLevel]} · {educationLevelLabels[job.educationLevel]}
                </p>
                {job.skillTags.length > 0 && <ul className="mt-3 flex flex-wrap gap-1.5" aria-label="岗位技术标签">
                  {job.skillTags.map(tag => <li key={tag} className="list-none rounded-full bg-primary-50 px-2 py-1 text-xs text-primary-800 dark:bg-primary-950 dark:text-primary-200">{tag}</li>)}
                </ul>}
                <p className="mt-3 whitespace-pre-line break-words text-sm text-slate-600 dark:text-slate-300">{job.description}</p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <StatusBadge active={job.status === 'PUBLISHED'}>
                  {job.status === 'PUBLISHED' ? '招聘中' : '已关闭'}
                </StatusBadge>
                <button type="button" disabled={busyId !== null || deleting} onClick={() => startEdit(job)}
                  className="inline-flex min-h-10 items-center gap-2 rounded-lg border border-slate-300 px-3 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700">
                  <Pencil className="size-[0.9375rem]" aria-hidden="true" />编辑
                </button>
                <button type="button" disabled={busyId !== null || deleting} onClick={() => void toggleStatus(job)}
                  className="inline-flex min-h-10 items-center gap-2 rounded-lg border border-slate-300 px-3 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700">
                  {job.status === 'PUBLISHED' ? <CircleX className="size-[0.9375rem]" aria-hidden="true" /> : <RotateCcw className="size-[0.9375rem]" aria-hidden="true" />}
                  {busyId === job.id ? '正在更新…' : job.status === 'PUBLISHED' ? '关闭岗位' : '重新发布'}
                </button>
                <button type="button" disabled={busyId !== null || deleting} onClick={() => setPendingDelete(job)}
                  aria-label={`删除岗位 ${job.title}`} title="删除岗位"
                  className="grid size-10 place-items-center rounded-lg border border-red-200 text-red-700 hover:bg-red-50 disabled:opacity-50 dark:border-red-900 dark:text-red-300 dark:hover:bg-red-950">
                  <Trash2 className="size-[1rem]" aria-hidden="true" />
                </button>
              </div>
            </article>
          ))}
        </div>}

      <Modal
        open={showForm}
        title={editingId === null ? '发布岗位' : '编辑岗位'}
        onClose={() => setShowForm(false)}
        busy={saving}
        widthClass="max-w-2xl"
      >
        <form className="grid gap-4" onSubmit={event => void save(event)}>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="岗位名称" value={form.title} maxLength={120} onChange={value => update('title', value)} />
            <SelectField label="用工类型" value={form.employmentType} options={employmentTypeLabels}
              onChange={value => update('employmentType', value as EmploymentType)} />
            <Field label="工作城市" value={form.city} maxLength={120} onChange={value => update('city', value)} />
            <SelectField label="经验要求" value={form.experienceLevel} options={experienceLevelLabels}
              onChange={value => update('experienceLevel', value as ExperienceLevel)} />
            <SelectField label="学历要求" value={form.educationLevel} options={educationLevelLabels}
              onChange={value => update('educationLevel', value as EducationLevel)} />
          </div>
          <div className="grid gap-3 rounded-xl border border-slate-200 p-4 dark:border-slate-700">
            <label className="flex min-h-8 items-center gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">
              <input type="checkbox" checked={form.salaryNegotiable}
                onChange={event => {
                  const salaryNegotiable = event.target.checked;
                  setForm(current => ({
                    ...current,
                    salaryNegotiable,
                    salaryMin: salaryNegotiable ? null : current.salaryMin,
                    salaryMax: salaryNegotiable ? null : current.salaryMax,
                  }));
                }}
                className="size-4 accent-primary-600" />
              薪资面议
            </label>
            {!form.salaryNegotiable && <div className="grid gap-4 sm:grid-cols-2">
              <label className="grid min-w-0 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">月薪下限（元）
                <input aria-label="月薪下限" className="dark-input min-h-11 min-w-0 rounded-xl px-3" type="number"
                  min="0.01" max="9999999999.99" step="0.01" required value={form.salaryMin ?? ''}
                  onChange={event => update('salaryMin', event.target.value === '' ? null : Number(event.target.value))} />
              </label>
              <label className="grid min-w-0 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">月薪上限（元）
                <input aria-label="月薪上限" className="dark-input min-h-11 min-w-0 rounded-xl px-3" type="number"
                  min="0.01" max="9999999999.99" step="0.01" required value={form.salaryMax ?? ''}
                  onChange={event => update('salaryMax', event.target.value === '' ? null : Number(event.target.value))} />
              </label>
            </div>}
            <p className="text-xs text-slate-500 dark:text-slate-400">薪资按人民币月薪填写</p>
          </div>
          <div className="grid gap-2">
            <label htmlFor="job-skill-tags" className="text-sm font-medium text-slate-700 dark:text-slate-200">技术标签</label>
            <div className="flex min-w-0 gap-2">
              <input id="job-skill-tags" className="dark-input min-h-11 min-w-0 flex-1 rounded-xl px-3"
                placeholder="输入标签后按 Enter 添加" maxLength={40} value={tagDraft}
                onChange={event => setTagDraft(event.target.value)}
                onKeyDown={event => {
                  if (event.key === 'Enter' || event.key === ',') {
                    event.preventDefault();
                    addTags();
                  }
                }} />
              <button type="button" disabled={!tagDraft.trim() || form.skillTags.length >= 20}
                onClick={() => addTags()}
                className="min-h-11 rounded-xl border border-slate-300 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700">添加</button>
            </div>
            <ul className="flex flex-wrap gap-2" aria-label="已添加技术标签">
              {form.skillTags.map(tag => <li key={tag} className="inline-flex max-w-full list-none items-center gap-1 rounded-full bg-primary-50 px-2.5 py-1.5 text-sm text-primary-800 dark:bg-primary-950 dark:text-primary-200">
                <span className="break-all">{tag}</span>
                <button type="button" aria-label={`移除标签 ${tag}`} onClick={() => update('skillTags', form.skillTags.filter(item => item !== tag))}
                  className="grid size-5 shrink-0 place-items-center rounded-full hover:bg-primary-100 dark:hover:bg-primary-900"><X className="size-[0.875rem]" aria-hidden="true" /></button>
              </li>)}
            </ul>
            <p className="text-xs text-slate-500 dark:text-slate-400">最多 20 个标签，每个标签最多 40 个字符</p>
          </div>
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">岗位描述
            <textarea className="dark-input min-h-36 resize-y rounded-xl px-3 py-2" required maxLength={20000}
              value={form.description} onChange={event => update('description', event.target.value)} />
          </label>
          {formError && <p className="text-sm text-red-700 dark:text-red-300" role="alert">{formError}</p>}
          <div className="flex flex-wrap justify-end gap-2 pt-2">
            <button type="button" disabled={saving} onClick={() => setShowForm(false)}
              className="min-h-10 rounded-xl border border-slate-300 px-4 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700">取消</button>
            <button disabled={saving} type="submit"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50">
              {editingId === null ? <BriefcaseBusiness className="size-[1rem]" aria-hidden="true" /> : <Save className="size-[1rem]" aria-hidden="true" />}
              {saving ? '正在保存…' : editingId === null ? '发布岗位' : '保存修改'}
            </button>
          </div>
        </form>
      </Modal>

      <ConfirmDialog
        open={pendingDelete !== null}
        title="删除岗位"
        message={`确定删除岗位“${pendingDelete?.title ?? ''}”吗？岗位将从管理页和招聘广场移除，已有会话和已分享简历仍可查看。`}
        confirmText="确定删除"
        confirmVariant="danger"
        loading={deleting}
        onCancel={() => setPendingDelete(null)}
        onConfirm={() => void deleteJob()}
      />
    </section>
  );
}

function Field({ label, value, maxLength, placeholder, onChange }: {
  label: string; value: string; maxLength: number; placeholder?: string; onChange: (value: string) => void;
}) {
  return <label className="grid min-w-0 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">{label}
    <input className="dark-input min-h-11 min-w-0 rounded-xl px-3" required maxLength={maxLength} placeholder={placeholder}
      value={value} onChange={event => onChange(event.target.value)} />
  </label>;
}

function SelectField<T extends string>({ label, value, options, onChange }: {
  label: string;
  value: T;
  options: Record<T, string>;
  onChange: (value: T) => void;
}) {
  return <label className="grid min-w-0 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">{label}
    <select className="dark-input min-h-11 min-w-0 rounded-xl px-3" value={value}
      onChange={event => onChange(event.target.value as T)}>
      {Object.entries(options).map(([option, text]) => <option key={option} value={option}>{text as string}</option>)}
    </select>
  </label>;
}
