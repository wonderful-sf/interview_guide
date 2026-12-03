import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { Loader2, MessageSquare, Pencil, Plus, Send, Sparkles, Trash2 } from 'lucide-react';
import ReactMarkdown from 'react-markdown';
import { assistantApi, type AssistantDecision, type AssistantDetail, type AssistantReply, type AssistantSession } from '../api/assistant';
import { getErrorMessage } from '../api/request';
import Modal from '../components/Modal';
import AssistantTurnCards, { PendingInterruptCard } from '../components/AssistantTurnCards';

const titles = { CANDIDATE: '求职助手', HR: '招聘助手' };
const placeholders = { CANDIDATE: '聊聊你的求职方向、简历或面试', HR: '聊聊岗位要求、职位描述或面试问题' };
const panel = 'min-w-0 rounded-xl border border-slate-200 bg-white dark:border-slate-700 dark:bg-slate-900';
const secondary = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-lg border border-slate-200 px-3 text-sm font-medium hover:bg-slate-100 disabled:opacity-50 dark:border-slate-700 dark:hover:bg-slate-800';
const primary = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-lg bg-primary-600 px-3 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50';
const field = 'w-full min-w-0 rounded-lg border border-slate-200 bg-transparent px-3 py-2 text-sm dark:border-slate-700';
const questionStyle = 'ml-auto w-fit max-w-[90%] whitespace-pre-wrap rounded-xl bg-primary-50 px-3 py-2 text-sm [overflow-wrap:anywhere] dark:bg-slate-800';
const stages: Record<string, string> = {
  ROUTING: '正在判断你的需求…', JOB_SEARCH: '正在搜索符合条件的岗位…',
  RELAX_SEARCH: '正在放宽一项条件重新搜索…', KNOWLEDGE_QA: '正在检索知识库…',
  CREATING_INTERVIEW: '正在生成面试题目并创建会话…', GENERAL_CHAT: '正在生成回复…',
};
const intents = { GENERAL_CHAT: '求职对话', JOB_SEARCH: '岗位推荐', MOCK_INTERVIEW: '模拟面试', KNOWLEDGE_QA: '知识库问答' };
const examples = [
  ['找岗位', '帮我找杭州的 Java 后端实习岗位'],
  ['模拟面试', '帮我准备一场 Java 后端模拟面试'],
  ['知识库问答', '从知识库查一下数据库事务的隔离级别'],
];

export default function AssistantChatPage({ role }: { role: keyof typeof titles }) {
  const [params, setParams] = useSearchParams();
  const selectedId = Number(params.get('session')) || 0;
  const [sessions, setSessions] = useState<AssistantSession[]>([]);
  const [detail, setDetail] = useState<AssistantDetail | null>(null);
  const [listLoading, setListLoading] = useState(true);
  const [listError, setListError] = useState('');
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState('');
  const [listRevision, setListRevision] = useState(0);
  const [detailRevision, setDetailRevision] = useState(0);
  const [draft, setDraft] = useState('');
  const [sending, setSending] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [dialog, setDialog] = useState<'rename' | 'delete' | null>(null);
  const [dialogError, setDialogError] = useState('');
  const [title, setTitle] = useState('');
  const [preview, setPreview] = useState({ stage: '', text: '', question: '' });
  const streamRequest = useRef<AbortController | null>(null);
  const lastReply = useRef<HTMLSpanElement>(null);
  const active = detail?.session.id === selectedId ? detail : null;
  const locked = sending || busy;

  useEffect(() => {
    const controller = new AbortController();
    setListLoading(true);
    setListError('');
    assistantApi.list(controller.signal)
      .then(rows => { if (!controller.signal.aborted) setSessions(rows); })
      .catch(reason => { if (!controller.signal.aborted) setListError(getErrorMessage(reason)); })
      .finally(() => { if (!controller.signal.aborted) setListLoading(false); });
    return () => controller.abort();
  }, [listRevision]);

  useEffect(() => {
    setDraft('');
    setError('');
    return () => {
      streamRequest.current?.abort();
    };
  }, [selectedId]);

  useEffect(() => {
    if (preview.text || active?.pendingInterrupt) lastReply.current?.scrollIntoView({ block: 'nearest' });
  }, [preview.text, active?.pendingInterrupt]);

  useEffect(() => {
    setDetail(null);
    setDetailError('');
    setDetailLoading(Boolean(selectedId));
    if (!selectedId) return;
    const controller = new AbortController();
    assistantApi.detail(selectedId, controller.signal)
      .then(result => { if (!controller.signal.aborted) setDetail(result); })
      .catch(reason => { if (!controller.signal.aborted) setDetailError(getErrorMessage(reason)); })
      .finally(() => { if (!controller.signal.aborted) setDetailLoading(false); });
    return () => controller.abort();
  }, [selectedId, detailRevision]);

  function moveToTop(session: AssistantSession) {
    setSessions(current => [session, ...current.filter(item => item.id !== session.id)]);
  }

  async function createSession() {
    setBusy(true);
    setError('');
    try {
      const session = await assistantApi.create();
      moveToTop(session);
      setParams({ session: String(session.id) });
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  async function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    await submit(draft.trim());
  }

  function applyReply(reply: AssistantReply) {
    setDetail(current => current?.session.id === reply.session.id
      ? { session: reply.session, turns: [...current.turns, reply.turn], pendingInterrupt: null } : current);
    moveToTop(reply.session);
    requestAnimationFrame(() => lastReply.current?.scrollIntoView({ block: 'nearest' }));
  }

  async function submit(question: string) {
    if (!active || !question || locked || active.pendingInterrupt) return;
    if (role === 'CANDIDATE') {
      await runStream(question);
      return;
    }

    setSending(true);
    setError('');
    try {
      const reply = await assistantApi.send(active.session.id, question, active.session.turnCount);
      applyReply(reply);
      setDraft(current => current.trim() === question ? '' : current);
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setSending(false);
    }
  }

  async function runStream(question: string, decision?: AssistantDecision) {
    if (!active || streamRequest.current || locked) return;
    const id = active.session.id;
    const controller = new AbortController();
    streamRequest.current = controller;
    setSending(true);
    setError('');
    setPreview({ stage: '正在处理…', text: '', question: decision ? '' : question });
    const callbacks: Parameters<typeof assistantApi.sendStream>[3] = {
      stage: event => setPreview(current => ({ ...current, stage: event.message || stages[event.stage] || current.stage })),
      chunk: text => setPreview(current => ({ ...current, text: current.text + text })),
      interrupt: pending => {
        setPreview({ stage: '', text: '', question: '' });
        setDetail(current => current?.session.id === id ? { ...current, pendingInterrupt: pending } : current);
        setDraft('');
      },
      done: reply => {
        setPreview({ stage: '', text: '', question: '' });
        applyReply(reply);
        setDraft('');
      },
    };
    try {
      if (decision) await assistantApi.confirmStream(id, decision, callbacks, controller.signal);
      else await assistantApi.sendStream(id, question, active.session.turnCount, callbacks, controller.signal);
    } catch (reason) {
      if (!controller.signal.aborted) setError(getErrorMessage(reason));
    } finally {
      if (streamRequest.current === controller) streamRequest.current = null;
      setSending(false);
      setPreview({ stage: '', text: '', question: '' });
    }
  }

  async function saveSession(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!active || locked || (dialog === 'rename' && !title.trim())) return;
    setBusy(true);
    setDialogError('');
    try {
      if (dialog === 'rename') {
        const session = await assistantApi.rename(active.session.id, title.trim());
        setDetailRevision(value => value + 1);
        moveToTop(session);
      } else {
        await assistantApi.remove(active.session.id);
        setSessions(current => current.filter(item => item.id !== active.session.id));
        setParams({});
      }
      setDialog(null);
    } catch (reason) {
      setDialogError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  function openDialog(mode: 'rename' | 'delete') {
    setTitle(active?.session.title ?? '');
    setDialogError('');
    setDialog(mode);
  }

  return (
    <section className="mx-auto w-full max-w-6xl space-y-4">
      <h1 className="flex items-center gap-2 text-xl font-semibold text-slate-900 dark:text-white sm:text-2xl">
        <Sparkles className="size-5 shrink-0 text-primary-600" aria-hidden />{titles[role]}
      </h1>
      <div className="grid gap-4 lg:grid-cols-[minmax(13rem,1fr)_minmax(0,3fr)]">
        <section aria-label="助手会话" className={panel}>
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 p-3 dark:border-slate-700">
            <h2 className="text-sm font-semibold">会话</h2>
            <button type="button" onClick={() => void createSession()} disabled={locked || listLoading} className={primary}>
              <Plus className="size-4" aria-hidden />新建会话
            </button>
          </div>
          {listLoading && <p role="status" className="p-3 text-sm">加载会话中…</p>}
          {listError && <div className="p-3">
            <p role="alert" className="mb-2 text-sm text-red-700 dark:text-red-300">{listError}</p>
            <button type="button" className={secondary} onClick={() => setListRevision(value => value + 1)}>重新加载会话</button>
          </div>}
          {!listLoading && !listError && sessions.length === 0 && <p className="p-3 text-sm text-slate-500 dark:text-slate-400">暂无会话</p>}
          <ul className="max-h-[min(13rem,32dvh)] space-y-1 overflow-y-auto p-2 lg:max-h-[65dvh]">
            {sessions.map(session => (
              <li key={session.id}>
                <Link
                  to={`?session=${session.id}`}
                  onClick={event => { if (locked) event.preventDefault(); }}
                  aria-disabled={locked || undefined}
                  aria-current={selectedId === session.id ? 'page' : undefined}
                  className={`flex min-h-10 items-center gap-2 rounded-lg px-2 text-sm hover:bg-slate-100 dark:hover:bg-slate-800 ${selectedId === session.id ? 'bg-primary-50 font-semibold text-primary-700 dark:bg-slate-800 dark:text-primary-200' : ''}`}
                >
                  <MessageSquare className="size-4 shrink-0" aria-hidden />
                  <span className="truncate" title={session.title}>{session.title}</span>
                </Link>
              </li>
            ))}
          </ul>
        </section>
        <section aria-label="对话" className={`${panel} flex min-h-[min(31rem,58dvh)] flex-col`}>
          {active && <header className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 p-3 dark:border-slate-700">
            <h2 className="min-w-0 flex-1 [overflow-wrap:anywhere] font-semibold">{active.session.title}</h2>
            <div className="flex gap-2">
              <button type="button" className={secondary} disabled={locked} onClick={() => openDialog('rename')} title="重命名会话" aria-label="重命名会话">
                <Pencil className="size-4" aria-hidden />
              </button>
              <button type="button" className={secondary} disabled={locked} onClick={() => openDialog('delete')} title="删除会话" aria-label="删除会话">
                <Trash2 className="size-4" aria-hidden />
              </button>
            </div>
          </header>}
          <div aria-label="对话消息" aria-live="polite" className="max-h-[55dvh] flex-1 space-y-4 overflow-y-auto p-3 sm:p-5">
            {detailLoading && <p role="status" className="text-sm">加载对话中…</p>}
            {detailError && <div>
              <p role="alert" className="mb-2 text-sm text-red-700 dark:text-red-300">{detailError}</p>
              <button type="button" className={secondary} onClick={() => setDetailRevision(value => value + 1)}>重新加载对话</button>
            </div>}
            {!selectedId && <p className="text-sm text-slate-500 dark:text-slate-400">新建会话，或从列表打开一段对话</p>}
            {active && active.turns.length === 0 && !active.pendingInterrupt && !sending && (
              <div className="space-y-3">
                <p className="text-sm text-slate-500 dark:text-slate-400">{placeholders[role]}</p>
                {role === 'CANDIDATE' && <div className="flex flex-wrap gap-2">
                  {examples.map(([label, question]) => <button key={label} type="button" className={secondary}
                    disabled={locked} onClick={() => void submit(question)}>{label}</button>)}
                </div>}
              </div>
            )}
            {active?.turns.map(turn => (
              <div key={turn.turnNumber} className="space-y-4">
                <p className={questionStyle}>{turn.question}</p>
                <div className="min-w-0 text-sm [overflow-wrap:anywhere]">
                  <div className="mb-1 flex flex-wrap items-center gap-2">
                    <span className="font-semibold">{titles[role]}</span>
                    {role === 'CANDIDATE' && turn.intent && <span className="rounded-full bg-primary-50 px-2 py-0.5 text-xs text-primary-700 dark:bg-slate-800 dark:text-primary-200">{intents[turn.intent]}</span>}
                  </div>
                  <div className="prose prose-sm prose-slate max-w-none overflow-x-auto dark:prose-invert"><ReactMarkdown>{turn.answer}</ReactMarkdown></div>
                  <AssistantTurnCards cards={turn.cards ?? []} />
                </div>
              </div>
            ))}
            {active?.pendingInterrupt && <>
              <p className={questionStyle}>{active.pendingInterrupt.question}</p>
              <PendingInterruptCard key={`${active.session.id}:${active.pendingInterrupt.expectedTurnCount}`}
                pending={active.pendingInterrupt} busy={locked}
                onDecision={decision => void runStream(active.pendingInterrupt!.question, decision)} />
            </>}
            {sending && (role === 'HR' || preview.stage) && <>
              {preview.question && !active?.pendingInterrupt && <p className={questionStyle}>{preview.question}</p>}
              <p role="status" className="flex items-center gap-2 text-sm text-slate-500">
                <Loader2 className="size-4 shrink-0 animate-spin" aria-hidden />{preview.stage || '正在生成回复…'}
              </p>
              {preview.text && <div className="prose prose-sm prose-slate max-w-none overflow-x-auto [overflow-wrap:anywhere] dark:prose-invert"><ReactMarkdown>{preview.text}</ReactMarkdown></div>}
            </>}
            <span ref={lastReply} />
          </div>
          {error && <div className="px-3 pb-2">
            <p role="alert" className="text-sm text-red-700 dark:text-red-300">{error}</p>
            {active && <button type="button" className="mt-1 text-sm text-primary-700 underline dark:text-primary-300"
              onClick={() => { setError(''); setDetailRevision(value => value + 1); }}>查看最新消息</button>}
          </div>}
          {active && <form onSubmit={send} className="border-t border-slate-200 p-3 dark:border-slate-700">
            <label className="sr-only" htmlFor="assistant-message">消息</label>
            <textarea id="assistant-message" value={draft} maxLength={4000} rows={2}
              placeholder={active.pendingInterrupt ? '请先确认或取消上方操作' : '输入消息'}
              disabled={Boolean(active.pendingInterrupt) || (role === 'CANDIDATE' && sending)}
              onChange={event => setDraft(event.target.value)} className={`${field} resize-y disabled:opacity-60`} />
            <div className="mt-2 flex justify-end">
              <button type="submit" className={primary} disabled={!draft.trim() || locked || Boolean(active.pendingInterrupt)}>
                <Send className="size-4" aria-hidden />发送
              </button>
            </div>
          </form>}
        </section>
      </div>

      <Modal open={dialog !== null} title={dialog === 'rename' ? '重命名会话' : '删除会话'} onClose={() => setDialog(null)} busy={busy}>
        <form onSubmit={saveSession} className="space-y-3">
          {dialog === 'rename' ? <div>
            <label htmlFor="assistant-title" className="mb-1 block text-sm font-medium">会话名称</label>
            <input id="assistant-title" className={field} value={title} onChange={event => setTitle(event.target.value)} maxLength={80} autoFocus />
          </div> : <p className="text-sm [overflow-wrap:anywhere]">删除「{active?.session.title}」及其全部消息？</p>}
          {dialogError && <p role="alert" className="text-sm text-red-700 dark:text-red-300">{dialogError}</p>}
          <div className="flex flex-wrap justify-end gap-2">
            <button type="button" disabled={busy} className={secondary} onClick={() => setDialog(null)}>取消</button>
            <button type="submit" disabled={busy || (dialog === 'rename' && !title.trim())}
              className={dialog === 'delete' ? primary.replace('primary-600', 'red-600').replace('primary-700', 'red-700') : primary}>
              {dialog === 'rename' ? '保存' : '确认删除'}
            </button>
          </div>
        </form>
      </Modal>
    </section>
  );
}
