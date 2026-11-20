import { useEffect, useState, type FormEvent, type KeyboardEvent } from 'react';
import { Download, Plus, Save, Trash2, X } from 'lucide-react';
import { hireuResumeApi, resumeGenderLabels, type EducationExperience, type OnlineResume, type OnlineResumeInput, type ProjectExperience, type ResumeGender, type WorkExperience } from '../../api/hireuResume';
import { getErrorMessage } from '../../api/request';

const emptyResume: OnlineResume = {
  id: null, candidateAccountId: 0, nickname: '', avatarUrl: null, fullName: '', gender: null, age: null,
  jobIntentions: [], skillTags: [], workExperiences: [], projectExperiences: [], educationExperiences: [],
  isPublic: true, updatedAt: null,
};

function TagInput({ label, values, placeholder, onChange }: {
  label: string;
  values: string[];
  placeholder: string;
  onChange: (values: string[]) => void;
}) {
  const [value, setValue] = useState('');

  function addTag() {
    const tag = value.trim().replace(/,$/, '');
    if (!tag || values.includes(tag)) {
      setValue('');
      return;
    }
    onChange([...values, tag]);
    setValue('');
  }

  function handleKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.nativeEvent.isComposing || event.keyCode === 229) return;
    if (event.key === 'Enter' || event.key === ',') {
      event.preventDefault();
      addTag();
    }
    if (event.key === 'Backspace' && value === '' && values.length > 0) {
      onChange(values.slice(0, -1));
    }
  }

  return <div className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">
    <span>{label}</span>
    <div className="flex min-h-11 flex-wrap items-center gap-2 rounded-lg border border-slate-300 bg-white px-2 py-2 focus-within:border-primary-500 dark:border-slate-600 dark:bg-slate-800">
      {values.map((tag, index) => <span key={`${tag}-${index}`} className="inline-flex min-h-8 max-w-full items-center gap-1 rounded-full bg-primary-50 px-2.5 text-sm text-primary-800 dark:bg-primary-950 dark:text-primary-200">
        <span className="min-w-0 [overflow-wrap:anywhere]">{tag}</span>
        <button type="button" className="grid size-5 shrink-0 place-items-center rounded-full hover:bg-primary-100 dark:hover:bg-primary-900"
          aria-label={`移除${tag}`} onClick={() => onChange(values.filter((_, itemIndex) => itemIndex !== index))}>
          <X className="size-[0.8125rem]" aria-hidden="true" />
        </button>
      </span>)}
      <input className="min-w-0 flex-1 border-0 bg-transparent px-1 py-1 text-sm outline-none placeholder:text-slate-400 focus:ring-0 dark:text-slate-100"
        aria-label={label} value={value} placeholder={placeholder} onChange={event => setValue(event.target.value)} onKeyDown={handleKeyDown}
        onBlur={addTag} />
    </div>
  </div>;
}

function Field({ label, children, className = '' }: { label: string; children: React.ReactNode; className?: string }) {
  return <label className={`grid min-w-0 gap-2 text-sm font-medium text-slate-700 dark:text-slate-200 ${className}`}>
    <span>{label}</span>{children}
  </label>;
}

function updateItem<T>(items: T[], index: number, next: Partial<T>): T[] {
  return items.map((item, itemIndex) => itemIndex === index ? { ...item, ...next } : item);
}

export default function OnlineResumeEditor() {
  const [resume, setResume] = useState(emptyResume);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  useEffect(() => {
    let active = true;
    void hireuResumeApi.get().then(value => { if (active) setResume(value); })
      .catch(reason => { if (active) setError(getErrorMessage(reason)); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, []);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setNotice('');
    const input: OnlineResumeInput = {
      fullName: resume.fullName?.trim() || null,
      gender: resume.gender,
      age: resume.age,
      jobIntentions: resume.jobIntentions,
      skillTags: resume.skillTags,
      workExperiences: resume.workExperiences,
      projectExperiences: resume.projectExperiences,
      educationExperiences: resume.educationExperiences,
      isPublic: resume.isPublic,
    };
    try {
      setResume(await hireuResumeApi.save(input));
      setNotice('在线简历已保存');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  async function exportPdf() {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const blob = await hireuResumeApi.exportPdf();
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = 'HireU在线简历.pdf';
      anchor.click();
      URL.revokeObjectURL(url);
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  function addWork() {
    const item: WorkExperience = { company: '', position: '', startDate: null, endDate: null, current: false, description: '' };
    setResume(value => ({ ...value, workExperiences: [...value.workExperiences, item] }));
  }

  function addProject() {
    const item: ProjectExperience = { name: '', role: '', startDate: null, endDate: null, technologies: [], description: '' };
    setResume(value => ({ ...value, projectExperiences: [...value.projectExperiences, item] }));
  }

  function addEducation() {
    const item: EducationExperience = { school: '', major: '', degree: '', startDate: null, endDate: null };
    setResume(value => ({ ...value, educationExperiences: [...value.educationExperiences, item] }));
  }

  if (loading) return <div className="grid min-h-32 place-items-center text-sm text-slate-500" aria-busy="true">
    正在加载在线简历…
  </div>;

  return <form onSubmit={event => void save(event)} className="flex max-h-[78vh] min-h-0 flex-col">
    <div className="min-h-0 flex-1 overflow-y-auto pr-1">
      <div className="grid gap-6 pb-5">
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-slate-200 pb-4 dark:border-slate-700">
        <p className="text-sm text-slate-500 dark:text-slate-400">填写求职意向并保存后，简历默认公开给 HR。</p>
        {resume.id !== null && <button type="button" disabled={busy} onClick={() => void exportPdf()}
          className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">
          <Download className="size-[0.9375rem]" aria-hidden="true" />导出 PDF
        </button>}
    </div>

    {error && <p className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
    {notice && <p className="rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}

    <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
      <Field label="姓名"><input className="dark-input min-h-10 w-full rounded-lg px-3" maxLength={80} value={resume.fullName ?? ''}
        onChange={event => setResume(value => ({ ...value, fullName: event.target.value }))} /></Field>
      <Field label="性别"><select className="dark-input min-h-10 w-full rounded-lg px-3" value={resume.gender ?? ''}
        onChange={event => setResume(value => ({ ...value, gender: (event.target.value || null) as ResumeGender | null }))}>
        <option value="">未填写</option>
        {Object.entries(resumeGenderLabels).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
      </select></Field>
      <Field label="年龄"><input className="dark-input min-h-10 w-full rounded-lg px-3" type="number" min={1} max={120} value={resume.age ?? ''}
        onChange={event => setResume(value => ({ ...value, age: event.target.value ? Number(event.target.value) : null }))} /></Field>
    </div>

    <TagInput label="求职意向" values={resume.jobIntentions} placeholder="输入岗位方向后按 Enter 添加"
      onChange={jobIntentions => setResume(value => ({ ...value, jobIntentions }))} />
    <TagInput label="技能标签" values={resume.skillTags} placeholder="输入技能后按 Enter 添加"
      onChange={skillTags => setResume(value => ({ ...value, skillTags }))} />

    <section className="grid gap-4 border-t border-slate-200 pt-5 dark:border-slate-700">
      <div className="flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">工作经历</h3>
        <button type="button" onClick={addWork} className="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-2 text-sm font-medium text-primary-700 hover:bg-primary-50 dark:text-primary-300 dark:hover:bg-primary-950"><Plus className="size-[1rem]" />添加经历</button>
      </div>
      {resume.workExperiences.map((work, index) => <fieldset key={index} className="grid gap-3 rounded-xl border border-slate-200 p-4 dark:border-slate-700">
        <div className="flex items-center justify-between gap-2">
          <legend className="text-sm font-medium text-slate-700 dark:text-slate-200">经历 {index + 1}</legend>
          <button type="button" aria-label={`删除工作经历 ${index + 1}`} onClick={() => setResume(value => ({ ...value, workExperiences: value.workExperiences.filter((_, i) => i !== index) }))}
            className="grid size-9 place-items-center rounded-lg text-slate-500 hover:bg-red-50 hover:text-red-600 dark:hover:bg-red-950"><Trash2 className="size-[1rem]" /></button>
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="公司"><input required className="dark-input min-h-10 rounded-lg px-3" value={work.company} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { company: event.target.value }) }))} /></Field>
          <Field label="职位"><input required className="dark-input min-h-10 rounded-lg px-3" value={work.position} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { position: event.target.value }) }))} /></Field>
          <Field label="开始时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" value={work.startDate ?? ''} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { startDate: event.target.value || null }) }))} /></Field>
          <Field label="结束时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" disabled={work.current} value={work.endDate ?? ''} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { endDate: event.target.value || null }) }))} /></Field>
        </div>
        <label className="inline-flex min-h-9 items-center gap-2 text-sm text-slate-700 dark:text-slate-200"><input type="checkbox" checked={work.current} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { current: event.target.checked, endDate: null }) }))} />目前在职</label>
        <Field label="工作内容与成果"><textarea required className="dark-input min-h-24 resize-y rounded-lg px-3 py-2" maxLength={3000} value={work.description} onChange={event => setResume(value => ({ ...value, workExperiences: updateItem(value.workExperiences, index, { description: event.target.value }) }))} /></Field>
      </fieldset>)}
    </section>

    <section className="grid gap-4 border-t border-slate-200 pt-5 dark:border-slate-700">
      <div className="flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">项目经历</h3>
        <button type="button" onClick={addProject} className="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-2 text-sm font-medium text-primary-700 hover:bg-primary-50 dark:text-primary-300 dark:hover:bg-primary-950"><Plus className="size-[1rem]" />添加项目</button>
      </div>
      {resume.projectExperiences.map((project, index) => <fieldset key={index} className="grid gap-3 rounded-xl border border-slate-200 p-4 dark:border-slate-700">
        <div className="flex items-center justify-between gap-2">
          <legend className="text-sm font-medium text-slate-700 dark:text-slate-200">项目 {index + 1}</legend>
          <button type="button" aria-label={`删除项目经历 ${index + 1}`} onClick={() => setResume(value => ({ ...value, projectExperiences: value.projectExperiences.filter((_, i) => i !== index) }))}
            className="grid size-9 place-items-center rounded-lg text-slate-500 hover:bg-red-50 hover:text-red-600 dark:hover:bg-red-950"><Trash2 className="size-[1rem]" /></button>
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="项目名称"><input required className="dark-input min-h-10 rounded-lg px-3" value={project.name} onChange={event => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { name: event.target.value }) }))} /></Field>
          <Field label="担任角色"><input className="dark-input min-h-10 rounded-lg px-3" value={project.role} onChange={event => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { role: event.target.value }) }))} /></Field>
          <Field label="开始时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" value={project.startDate ?? ''} onChange={event => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { startDate: event.target.value || null }) }))} /></Field>
          <Field label="结束时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" value={project.endDate ?? ''} onChange={event => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { endDate: event.target.value || null }) }))} /></Field>
        </div>
        <TagInput label="项目技术" values={project.technologies} placeholder="输入技术后按 Enter 添加"
          onChange={technologies => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { technologies }) }))} />
        <Field label="项目说明与成果"><textarea required className="dark-input min-h-24 resize-y rounded-lg px-3 py-2" maxLength={3000} value={project.description} onChange={event => setResume(value => ({ ...value, projectExperiences: updateItem(value.projectExperiences, index, { description: event.target.value }) }))} /></Field>
      </fieldset>)}
    </section>

    <section className="grid gap-4 border-t border-slate-200 pt-5 dark:border-slate-700">
      <div className="flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">教育经历</h3>
        <button type="button" onClick={addEducation} className="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-2 text-sm font-medium text-primary-700 hover:bg-primary-50 dark:text-primary-300 dark:hover:bg-primary-950"><Plus className="size-[1rem]" />添加教育经历</button>
      </div>
      {resume.educationExperiences.map((education, index) => <fieldset key={index} className="grid gap-3 rounded-xl border border-slate-200 p-4 dark:border-slate-700">
        <div className="flex items-center justify-between gap-2">
          <legend className="text-sm font-medium text-slate-700 dark:text-slate-200">教育经历 {index + 1}</legend>
          <button type="button" aria-label={`删除教育经历 ${index + 1}`} onClick={() => setResume(value => ({ ...value, educationExperiences: value.educationExperiences.filter((_, i) => i !== index) }))}
            className="grid size-9 place-items-center rounded-lg text-slate-500 hover:bg-red-50 hover:text-red-600 dark:hover:bg-red-950"><Trash2 className="size-[1rem]" /></button>
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label="学校"><input required className="dark-input min-h-10 rounded-lg px-3" value={education.school} onChange={event => setResume(value => ({ ...value, educationExperiences: updateItem(value.educationExperiences, index, { school: event.target.value }) }))} /></Field>
          <Field label="专业"><input className="dark-input min-h-10 rounded-lg px-3" value={education.major} onChange={event => setResume(value => ({ ...value, educationExperiences: updateItem(value.educationExperiences, index, { major: event.target.value }) }))} /></Field>
          <Field label="学历"><input className="dark-input min-h-10 rounded-lg px-3" value={education.degree} onChange={event => setResume(value => ({ ...value, educationExperiences: updateItem(value.educationExperiences, index, { degree: event.target.value }) }))} /></Field>
          <Field label="开始时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" value={education.startDate ?? ''} onChange={event => setResume(value => ({ ...value, educationExperiences: updateItem(value.educationExperiences, index, { startDate: event.target.value || null }) }))} /></Field>
          <Field label="结束时间"><input className="dark-input min-h-10 rounded-lg px-3" type="date" value={education.endDate ?? ''} onChange={event => setResume(value => ({ ...value, educationExperiences: updateItem(value.educationExperiences, index, { endDate: event.target.value || null }) }))} /></Field>
        </div>
      </fieldset>)}
    </section>
      </div>
    </div>

    <div className="flex shrink-0 flex-wrap items-center justify-between gap-4 border-t border-slate-200 bg-white py-3 dark:border-slate-700 dark:bg-slate-800">
      <label className="inline-flex min-h-10 items-center gap-2 text-sm text-slate-700 dark:text-slate-200">
        <input type="checkbox" checked={resume.isPublic} onChange={event => setResume(value => ({ ...value, isPublic: event.target.checked }))} />
        在 HR 简历广场公开
      </label>
      <button type="submit" disabled={busy} className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50">
        <Save className="size-[0.9375rem]" aria-hidden="true" />{busy ? '正在保存' : '保存在线简历'}
      </button>
    </div>
  </form>;
}
