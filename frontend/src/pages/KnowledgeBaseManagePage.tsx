import { useCallback, useEffect, useRef, useState } from 'react';
import { AlertCircle, CheckCircle, Clock, Download, FileText, Loader2, MessageSquare, Pencil, RefreshCw, Search, Trash2, Upload } from 'lucide-react';
import { knowledgeBaseApi, type KnowledgeBaseItem, type KnowledgeBaseStats, type SortOption, type VectorStatus } from '../api/knowledgebase';
import { getErrorMessage } from '../api/request';
import Modal from '../components/Modal';

interface KnowledgeBaseManagePageProps {
  onUpload?: () => void;
  onChat: () => void;
}

const statuses = {
  NOT_INDEXED: { label: '未向量化', icon: Clock, color: 'text-slate-500 dark:text-slate-400' },
  PENDING: { label: '等待向量化', icon: Clock, color: 'text-amber-600 dark:text-amber-400' },
  PROCESSING: { label: '向量化中', icon: Loader2, color: 'animate-spin text-primary-500' },
  COMPLETED: { label: '已完成', icon: CheckCircle, color: 'text-green-600 dark:text-green-400' },
  FAILED: { label: '向量化失败', icon: AlertCircle, color: 'text-red-600 dark:text-red-400' },
} satisfies Record<VectorStatus, { label: string; icon: typeof Clock; color: string }>;

const card = 'min-w-0 rounded-xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5 dark:border-slate-700 dark:bg-slate-800';
const field = 'min-h-11 w-full min-w-0 rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm text-slate-800 focus:border-primary-500 focus:outline-none dark:border-slate-600 dark:bg-slate-900 dark:text-slate-100';
const secondary = 'inline-flex min-h-11 items-center justify-center gap-2 rounded-lg border border-slate-200 px-3 py-2 text-sm font-medium text-slate-700 transition-colors hover:bg-slate-100 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700';
const primary = 'inline-flex min-h-11 items-center justify-center gap-2 rounded-lg bg-primary-500 px-3 py-2 text-sm font-semibold text-white transition-colors hover:bg-primary-600 disabled:opacity-50';

function formatFileSize(bytes: number): string {
  if (bytes === 0) return '0 B';
  const index = Math.min(3, Math.floor(Math.log(bytes) / Math.log(1024)));
  return Number((bytes / (1024 ** index)).toFixed(1)) + ' ' + ['B', 'KB', 'MB', 'GB'][index];
}

export default function KnowledgeBaseManagePage({ onUpload, onChat }: KnowledgeBaseManagePageProps) {
  const canManage = Boolean(onUpload);
  const [documents, setDocuments] = useState<KnowledgeBaseItem[]>([]);
  const [stats, setStats] = useState<KnowledgeBaseStats | null>(null);
  const [categories, setCategories] = useState<string[]>([]);
  const [keyword, setKeyword] = useState('');
  const [category, setCategory] = useState('');
  const [status, setStatus] = useState<VectorStatus | ''>('');
  const [sort, setSort] = useState<SortOption>('time');
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [actionError, setActionError] = useState('');
  const [busy, setBusy] = useState(false);
  const [reading, setReading] = useState<KnowledgeBaseItem | null>(null);
  const [deleting, setDeleting] = useState<KnowledgeBaseItem | null>(null);
  const [editing, setEditing] = useState<KnowledgeBaseItem | null>(null);
  const [categoryDraft, setCategoryDraft] = useState('');
  const [dialogError, setDialogError] = useState('');
  const requestId = useRef(0);

  const load = useCallback(async (quiet = false) => {
    const id = ++requestId.current;
    if (!quiet) setLoading(true);
    try {
      const list = keyword.trim() ? knowledgeBaseApi.search(keyword.trim())
        : category ? knowledgeBaseApi.getByCategory(category)
        : knowledgeBaseApi.getAllKnowledgeBases(sort, status || undefined);
      const [items, availableCategories, counts] = await Promise.all([
        list, knowledgeBaseApi.getAllCategories(), canManage ? knowledgeBaseApi.getStatistics() : null,
      ]);
      if (id !== requestId.current) return;
      setDocuments(items);
      setCategories(availableCategories);
      setStats(counts);
      setLoadError('');
    } catch (error) {
      if (id === requestId.current) setLoadError(getErrorMessage(error));
    } finally {
      if (id === requestId.current) setLoading(false);
    }
  }, [canManage, category, keyword, sort, status]);

  const refresh = useRef(load);
  useEffect(() => {
    refresh.current = load;
    void load();
    return () => { requestId.current++; };
  }, [load]);

  const indexing = documents.some(doc => doc.vectorStatus === 'PENDING' || doc.vectorStatus === 'PROCESSING');
  useEffect(() => {
    if (!indexing || loading) return;
    const timer = setInterval(() => void load(true), 5_000);
    return () => clearInterval(timer);
  }, [indexing, load, loading]);

  async function revectorize(id: number) {
    setActionError('');
    setBusy(true);
    try {
      await knowledgeBaseApi.revectorize(id);
      await refresh.current(true);
    } catch (error) {
      setActionError(getErrorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  async function download(doc: KnowledgeBaseItem) {
    setActionError('');
    try {
      const data = await knowledgeBaseApi.downloadKnowledgeBase(doc.id);
      const url = URL.createObjectURL(data);
      const link = document.createElement('a');
      link.href = url;
      link.download = doc.originalFilename;
      document.body.appendChild(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1_000);
    } catch (error) {
      setActionError(getErrorMessage(error));
    }
  }

  function closeEdit() {
    setDeleting(null);
    setEditing(null);
    setDialogError('');
  }

  async function saveEdit() {
    setBusy(true);
    setDialogError('');
    try {
      if (deleting) await knowledgeBaseApi.deleteKnowledgeBase(deleting.id);
      else if (editing) await knowledgeBaseApi.updateCategory(editing.id, categoryDraft.trim() || null);
      closeEdit();
      await refresh.current(true);
    } catch (error) {
      setDialogError(getErrorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="mx-auto w-full min-w-0 max-w-7xl space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-bold text-slate-900 dark:text-white">{canManage ? '知识库管理' : '全局知识库'}</h1>
        <div className="flex flex-wrap gap-2">
          {onUpload && <button type="button" className={primary} onClick={onUpload}><Upload className="size-4" aria-hidden />上传知识库</button>}
          <button type="button" className={secondary} onClick={onChat}><MessageSquare className="size-4" aria-hidden />问答助手</button>
        </div>
      </div>

      {stats && (
        <dl className="grid gap-3 sm:grid-cols-3">
          {([
            ['知识库总数', stats.totalCount],
            ['总提问次数', stats.totalQuestionCount],
            ['总访问次数', stats.totalAccessCount],
          ] as const).map(([label, count]) => (
            <div className={card} key={label}>
              <dt className="text-sm text-slate-500 dark:text-slate-400">{label}</dt>
              <dd className="mt-1 text-xl font-semibold text-slate-900 dark:text-white">{count.toLocaleString()}</dd>
            </div>
          ))}
        </dl>
      )}

      <div className={card + ' grid gap-3 sm:grid-cols-2 xl:grid-cols-4'}>
        <label className="relative block min-w-0">
          <Search className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-slate-400" aria-hidden />
          <input aria-label="搜索知识库" className={field + ' pl-9'} placeholder="搜索知识库名称" value={keyword}
            onChange={event => { setKeyword(event.target.value); setCategory(''); setStatus(''); }} />
        </label>
        <select aria-label="知识库分类" className={field} value={category}
          onChange={event => { setCategory(event.target.value); setKeyword(''); setStatus(''); }}>
          <option value="">全部分类</option>
          {categories.map(value => <option value={value} key={value}>{value}</option>)}
        </select>
        <select aria-label="知识库排序" className={field} value={sort}
          onChange={event => { setSort(event.target.value as SortOption); setCategory(''); setKeyword(''); }}>
          <option value="time">按时间排序</option>
          <option value="size">按大小排序</option>
          <option value="access">按访问排序</option>
          <option value="question">按提问排序</option>
        </select>
        {canManage && (
          <select aria-label="向量化状态" className={field} value={status}
            onChange={event => { setStatus(event.target.value as VectorStatus | ''); setKeyword(''); setCategory(''); }}>
            <option value="">全部状态</option>
            {Object.entries(statuses).map(([value, info]) => <option key={value} value={value}>{info.label}</option>)}
          </select>
        )}
      </div>

      {actionError && <p role="alert" className="text-sm text-red-600 dark:text-red-300">{actionError}</p>}
      {loadError ? (
        <div className={card}>
          <p role="alert" className="mb-3 text-sm text-red-600 dark:text-red-300">{loadError}</p>
          <button type="button" className={secondary} onClick={() => void load()}>重新加载</button>
        </div>
      ) : loading ? (
        <p className="flex items-center gap-2 text-sm text-slate-500" role="status">
          <Loader2 className="size-4 animate-spin" aria-hidden />加载知识库…
        </p>
      ) : documents.length === 0 ? (
        <div className={card + ' text-sm text-slate-500 dark:text-slate-400'}>
          <p>{keyword || category || status ? '没有符合条件的文档' : '暂无知识库文档'}</p>
        </div>
      ) : (
        <div className="grid gap-3 xl:grid-cols-2">
          {documents.map(doc => {
            const info = statuses[doc.vectorStatus];
            const Status = info.icon;
            const active = doc.vectorStatus === 'PENDING' || doc.vectorStatus === 'PROCESSING';
            return (
              <article className={card} key={doc.id}>
                <div className="flex min-w-0 items-start gap-3">
                  <div className="flex size-10 shrink-0 items-center justify-center rounded-lg bg-primary-50 text-primary-600 dark:bg-primary-900/30 dark:text-primary-300">
                    <FileText className="size-5" aria-hidden />
                  </div>
                  <div className="min-w-0">
                    <h2 className="font-semibold text-slate-900 [overflow-wrap:anywhere] dark:text-white">{doc.name}</h2>
                    <p className="mt-1 text-xs text-slate-500 [overflow-wrap:anywhere] dark:text-slate-400">
                      {doc.originalFilename} · {formatFileSize(doc.fileSize)}
                    </p>
                  </div>
                </div>
                <div className="mt-3 flex flex-wrap items-center gap-2 text-xs text-slate-600 dark:text-slate-300">
                  <span className="max-w-full rounded-full bg-slate-100 px-2.5 py-1 [overflow-wrap:anywhere] dark:bg-slate-700">{doc.category ?? '未分类'}</span>
                  <span className="inline-flex items-center gap-1" title={canManage ? doc.vectorError ?? undefined : undefined}>
                    <Status className={'size-4 ' + info.color} aria-hidden />{info.label}
                  </span>
                  {canManage && <span>{doc.questionCount} 次提问</span>}
                  <time dateTime={doc.uploadedAt}>{new Date(doc.uploadedAt).toLocaleDateString('zh-CN')}</time>
                </div>
                {canManage && doc.vectorError && <p className="mt-2 text-xs text-red-600 dark:text-red-400">{doc.vectorError}</p>}
                <div className="mt-4 flex flex-wrap gap-2">
                  <button type="button" className={secondary} onClick={() => setReading(doc)}>阅读</button>
                  <button type="button" className={secondary} onClick={() => void download(doc)}>
                    <Download className="size-4" aria-hidden />下载原件
                  </button>
                  {canManage && (
                    <>
                      <button type="button" className={secondary} disabled={busy} onClick={() => { setEditing(doc); setCategoryDraft(doc.category ?? ''); }}>
                        <Pencil className="size-4" aria-hidden />编辑分类
                      </button>
                      {!active && (
                        <button type="button" className={secondary} disabled={busy} onClick={() => void revectorize(doc.id)}>
                          <RefreshCw className="size-4" aria-hidden />{doc.vectorStatus === 'NOT_INDEXED' ? '生成向量' : '重新向量化'}
                        </button>
                      )}
                      <button type="button" className={secondary} disabled={busy} onClick={() => setDeleting(doc)}>
                        <Trash2 className="size-4 text-red-500" aria-hidden />删除
                      </button>
                    </>
                  )}
                </div>
              </article>
            );
          })}
        </div>
      )}

      {reading && <DocumentReader doc={reading} onClose={() => setReading(null)} />}
      {(editing || deleting) && (
        <Modal open title={editing ? '编辑分类' : '删除知识库文档'} onClose={closeEdit} busy={busy}>
          <form className="space-y-4" onSubmit={event => { event.preventDefault(); void saveEdit(); }}>
            {editing ? (
              <label className="block text-sm font-medium text-slate-700 dark:text-slate-200">分类
                <input className={field + ' mt-2'} list="knowledgebase-categories" maxLength={100}
                  value={categoryDraft} onChange={event => setCategoryDraft(event.target.value)} disabled={busy} />
                <datalist id="knowledgebase-categories">{categories.map(value => <option key={value} value={value} />)}</datalist>
              </label>
            ) : (
              <p className="text-sm text-slate-600 [overflow-wrap:anywhere] dark:text-slate-300">确定删除「{deleting?.name}」？</p>
            )}
            {dialogError && <p role="alert" className="text-sm text-red-600 dark:text-red-300">{dialogError}</p>}
            <div className="flex flex-wrap justify-end gap-2">
              <button type="button" className={secondary} disabled={busy} onClick={closeEdit}>取消</button>
              <button type="submit" className={primary} disabled={busy}>{busy ? '处理中…' : editing ? '保存分类' : '确认删除'}</button>
            </div>
          </form>
        </Modal>
      )}
    </div>
  );
}

function DocumentReader({ doc, onClose }: { doc: KnowledgeBaseItem; onClose: () => void }) {
  const [content, setContent] = useState<string | null>(null);
  const [error, setError] = useState('');
  useEffect(() => {
    let active = true;
    void knowledgeBaseApi.getDocumentText(doc.id).then(
      value => { if (active) setContent(value ?? ''); },
      failure => { if (active) setError(getErrorMessage(failure)); },
    );
    return () => { active = false; };
  }, [doc.id]);

  return (
    <Modal open title={doc.name} widthClass="max-w-4xl [overflow-wrap:anywhere]" onClose={onClose}>
      {error ? (
        <p className="text-sm text-red-600 dark:text-red-300" role="alert">{error}</p>
      ) : content === null ? (
        <p className="text-sm text-slate-500" role="status">正在读取正文…</p>
      ) : (
        <div tabIndex={0} className="max-h-[60dvh] overflow-y-auto whitespace-pre-wrap rounded-lg bg-slate-50 p-4 text-sm leading-relaxed text-slate-800 dark:bg-slate-900 dark:text-slate-200">
          {content || '暂无可阅读的正文。'}
        </div>
      )}
      <div className="mt-4 flex justify-end">
        <button type="button" className={secondary} onClick={onClose}>关闭</button>
      </div>
    </Modal>
  );
}
