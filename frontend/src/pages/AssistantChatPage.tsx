import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  ArrowUp, BookOpen, Briefcase, Brain, ClipboardCheck, FileText, Loader2,
  PanelLeft, Pencil, Sparkles, SquarePen, Trash2, Users,
} from 'lucide-react';
import ReactMarkdown from 'react-markdown';
import {
  assistantApi,
  type AssistantDecision,
  type AssistantDetail,
  type AssistantReply,
  type AssistantSession,
} from '../api/assistant';
import { getErrorMessage } from '../api/request';
import Modal from '../components/Modal';
import AssistantTurnCards, { PendingInterruptCard } from '../components/AssistantTurnCards';

const titles = { CANDIDATE: '求职助手', HR: '招聘助手' };
const greetings = { CANDIDATE: '需要我为你做些什么？', HR: '需要我帮你处理哪些招聘事务？' };
const placeholders = {
  CANDIDATE: '问问求职助手：找岗位、模拟面试或查知识库…',
  HR: '让招聘助手筛选候选人、发起沟通或起草 JD…',
};
const secondary = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-100 disabled:opacity-50 dark:border-slate-700 dark:text-slate-200 dark:hover:bg-slate-800';
const primary = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-primary-600 px-3 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50';
const danger = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-red-600 px-3 text-sm font-semibold text-white hover:bg-red-700 disabled:opacity-50';
const field = 'w-full min-w-0 rounded-xl border border-slate-200 bg-transparent px-3 py-2 text-sm dark:border-slate-700';
const userBubble = 'ml-auto w-fit max-w-[88%] whitespace-pre-wrap rounded-2xl bg-slate-100 px-4 py-2.5 text-sm leading-relaxed text-slate-900 [overflow-wrap:anywhere] dark:bg-slate-800 dark:text-slate-100 sm:max-w-[78%]';
const stages: Record<string, string> = {
  ROUTING: '正在判断你的需求…',
  JOB_SEARCH: '正在搜索符合条件的岗位…',
  CANDIDATE_SEARCH: '正在筛选候选人…',
  RELAX_SEARCH: '正在放宽一项条件重新搜索…',
  KNOWLEDGE_QA: '正在检索知识库…',
  CREATING_INTERVIEW: '正在生成面试题目并创建会话…',
  CONVERSATION_REUSED: '该候选人已沟通过，正在打开原会话…',
  CREATING_CONVERSATION: '正在发起沟通…',
  GENERAL_CHAT: '正在生成回复…',
};
const candidateIntents: Record<string, string> = {
  GENERAL_CHAT: '求职对话',
  JOB_SEARCH: '岗位推荐',
  MOCK_INTERVIEW: '模拟面试',
  KNOWLEDGE_QA: '知识库问答',
};
const hrIntents: Record<string, string> = {
  GENERAL_CHAT: '招聘对话',
  CANDIDATE_SEARCH: '候选人推荐',
  START_CONVERSATION: '发起沟通',
};
const examples = {
  CANDIDATE: [
    { icon: Briefcase, label: '帮我找杭州的 Java 后端实习岗位', question: '帮我找杭州的 Java 后端实习岗位' },
    { icon: ClipboardCheck, label: '帮我准备一场 Java 后端模拟面试', question: '帮我准备一场 Java 后端模拟面试' },
    { icon: BookOpen, label: '从知识库查一下数据库事务的隔离级别', question: '从知识库查一下数据库事务的隔离级别' },
  ],
  HR: [
    { icon: Users, label: '帮我为在招岗位筛选合适的候选人', question: '帮我为在招岗位筛选合适的候选人' },
    { icon: FileText, label: '帮我起草一份 Java 后端岗位 JD', question: '帮我起草一份 Java 后端岗位 JD' },
    { icon: ClipboardCheck, label: '帮我准备一份 Java 后端面试提纲', question: '帮我准备一份 Java 后端面试提纲' },
  ],
};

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
  const [dialogTarget, setDialogTarget] = useState<AssistantSession | null>(null);
  const [dialogError, setDialogError] = useState('');
  const [title, setTitle] = useState('');
  const [preview, setPreview] = useState({ stage: '', text: '', question: '' });
  const [sidebarOpen, setSidebarOpen] = useState(true);
  const [memoryOpen, setMemoryOpen] = useState(false);
  const [memoryItems, setMemoryItems] = useState<{ key: string; text: string }[]>([]);
  const [memoryEnabled, setMemoryEnabled] = useState(false);
  const [memoryBusy, setMemoryBusy] = useState(false);
  const [memoryError, setMemoryError] = useState('');

  const streamRequest = useRef<AbortController | null>(null);
  const streamSessionId = useRef<number>(0);
  const skipDetailFetchId = useRef<number>(0);
  const lastReply = useRef<HTMLSpanElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);

  const active = selectedId > 0 && detail?.session.id === selectedId ? detail : null;
  const locked = sending || busy;
  const hasMessages = Boolean(
    active && (active.turns.length > 0 || active.pendingInterrupt),
  ) || Boolean(sending && (preview.question || preview.stage || preview.text));
  const isNewChatView = !selectedId && !hasMessages && !detailLoading && !detailError;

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
    if (streamSessionId.current && streamSessionId.current !== selectedId) {
      streamRequest.current?.abort();
    }
    if (skipDetailFetchId.current && skipDetailFetchId.current === selectedId) {
      skipDetailFetchId.current = 0;
      return;
    }
    setDraft('');
    setError('');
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

  useEffect(() => () => {
    streamRequest.current?.abort();
  }, []);

  useEffect(() => {
    if (preview.text || active?.pendingInterrupt) {
      lastReply.current?.scrollIntoView({ block: 'nearest' });
    }
  }, [preview.text, active?.pendingInterrupt]);

  function moveToTop(session: AssistantSession) {
    setSessions(current => [session, ...current.filter(item => item.id !== session.id)]);
  }

  function startNewChat() {
    if (locked) return;
    setParams({});
    setDetail(null);
    setDetailError('');
    setError('');
    setDraft('');
    requestAnimationFrame(() => inputRef.current?.focus());
  }

  function selectSession(id: number) {
    if (locked) return;
    if (id === selectedId) return;
    setParams({ session: String(id) });
  }

  function applyReply(reply: AssistantReply) {
    setDetail(current => current?.session.id === reply.session.id
      ? { session: reply.session, turns: [...current.turns, reply.turn], pendingInterrupt: null }
      : { session: reply.session, turns: [reply.turn], pendingInterrupt: null });
    moveToTop(reply.session);
    requestAnimationFrame(() => lastReply.current?.scrollIntoView({ block: 'nearest' }));
  }

  async function ensureActiveSession(): Promise<AssistantDetail | null> {
    if (active) return active;
    if (selectedId > 0) return null;
    const session = await assistantApi.create();
    const initial: AssistantDetail = { session, turns: [], pendingInterrupt: null };
    moveToTop(session);
    setDetail(initial);
    skipDetailFetchId.current = session.id;
    streamSessionId.current = session.id;
    setParams({ session: String(session.id) }, { replace: true });
    return initial;
  }

  async function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    await submit(draft.trim());
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void submit(draft.trim());
    }
  }

  async function submit(question: string) {
    if (!question || locked || active?.pendingInterrupt || (selectedId > 0 && !active)) return;
    setError('');
    let target = active;
    if (!target) {
      setSending(true);
      setPreview({ stage: '正在创建新对话…', text: '', question });
      try {
        target = await ensureActiveSession();
      } catch (reason) {
        setError(getErrorMessage(reason));
        setSending(false);
        setPreview({ stage: '', text: '', question: '' });
        return;
      }
      if (!target) {
        setSending(false);
        setPreview({ stage: '', text: '', question: '' });
        return;
      }
    }
    await runStream(target, question);
  }

  async function runStream(target: AssistantDetail, question: string, decision?: AssistantDecision) {
    if (streamRequest.current) return;
    const id = target.session.id;
    const controller = new AbortController();
    streamRequest.current = controller;
    streamSessionId.current = id;
    setSending(true);
    setError('');
    setDraft('');
    setPreview({ stage: '正在处理…', text: '', question: decision ? '' : question });
    const callbacks: Parameters<typeof assistantApi.sendStream>[3] = {
      stage: event => setPreview(current => ({ ...current, stage: event.message || stages[event.stage] || current.stage })),
      chunk: text => setPreview(current => ({ ...current, text: current.text + text })),
      interrupt: pending => {
        setPreview({ stage: '', text: '', question: '' });
        setDetail(current => current?.session.id === id ? { ...current, pendingInterrupt: pending } : current);
      },
      done: reply => {
        setPreview({ stage: '', text: '', question: '' });
        applyReply(reply);
      },
    };
    try {
      if (decision) await assistantApi.confirmStream(id, decision, callbacks, controller.signal);
      else await assistantApi.sendStream(id, question, target.session.turnCount, callbacks, controller.signal);
    } catch (reason) {
      if (!controller.signal.aborted) {
        setError(getErrorMessage(reason));
        if (!decision) setDraft(current => current || question);
      }
    } finally {
      if (streamRequest.current === controller) {
        streamRequest.current = null;
        streamSessionId.current = 0;
      }
      setSending(false);
      setPreview({ stage: '', text: '', question: '' });
    }
  }

  async function saveSession(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!dialogTarget || locked || (dialog === 'rename' && !title.trim())) return;
    setBusy(true);
    setDialogError('');
    try {
      if (dialog === 'rename') {
        const session = await assistantApi.rename(dialogTarget.id, title.trim());
        moveToTop(session);
        setDetail(current => current?.session.id === session.id ? { ...current, session } : current);
      } else {
        await assistantApi.remove(dialogTarget.id);
        setSessions(current => current.filter(item => item.id !== dialogTarget.id));
        if (selectedId === dialogTarget.id) {
          setParams({});
          setDetail(null);
        }
      }
      setDialog(null);
      setDialogTarget(null);
    } catch (reason) {
      setDialogError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  async function loadMemories() {
    setMemoryBusy(true);
    setMemoryError('');
    try {
      const result = await assistantApi.memories();
      setMemoryItems(result.items);
      setMemoryEnabled(result.enabled);
    } catch (reason) {
      setMemoryError(getErrorMessage(reason));
    } finally {
      setMemoryBusy(false);
    }
  }

  async function removeMemory(key: string) {
    setMemoryBusy(true);
    setMemoryError('');
    try {
      await assistantApi.deleteMemory(key);
      setMemoryItems(items => items.filter(item => item.key !== key));
    } catch (reason) {
      setMemoryError(getErrorMessage(reason));
    } finally {
      setMemoryBusy(false);
    }
  }

  function openDialog(mode: 'rename' | 'delete', session: AssistantSession) {
    setDialogTarget(session);
    setTitle(session.title);
    setDialogError('');
    setDialog(mode);
  }

  const inputDisabled = Boolean(active?.pendingInterrupt) || (selectedId > 0 && !active) || sending || busy;
  const canSubmit = Boolean(draft.trim()) && !locked && !active?.pendingInterrupt && (selectedId === 0 || Boolean(active));
  const roleExamples = examples[role];
  const intentLabels = role === 'HR' ? hrIntents : candidateIntents;

  const composer = (
    <form
      onSubmit={send}
      className="w-full rounded-2xl border border-slate-200/90 bg-white p-2 shadow-sm transition-shadow focus-within:border-primary-400 focus-within:ring-2 focus-within:ring-primary-500/15 dark:border-slate-700 dark:bg-slate-900"
    >
      <label className="sr-only" htmlFor="assistant-message">消息</label>
      <textarea
        ref={inputRef}
        id="assistant-message"
        value={draft}
        maxLength={4000}
        rows={isNewChatView ? 2 : 1}
        placeholder={active?.pendingInterrupt ? '请先确认或取消上方操作' : placeholders[role]}
        disabled={inputDisabled}
        onKeyDown={handleKeyDown}
        onChange={event => setDraft(event.target.value)}
        className="w-full min-w-0 resize-none border-0 bg-transparent px-2.5 py-2 text-sm leading-relaxed text-slate-900 placeholder:text-slate-400 focus:outline-none disabled:opacity-60 dark:text-slate-100 [field-sizing:content] max-h-40"
      />
      <div className="flex items-center justify-between gap-2 px-1.5 pt-1">
        <span className="hidden text-xs text-slate-400 sm:inline">
          {active?.pendingInterrupt ? '请先确认或取消上方操作' : 'Enter 发送 · Shift+Enter 换行'}
        </span>
        <button
          type="submit"
          disabled={!canSubmit}
          aria-label="发送消息"
          title="发送（Enter）"
          className="ml-auto inline-flex size-9 shrink-0 items-center justify-center rounded-full bg-slate-900 text-white transition-colors hover:bg-primary-600 disabled:bg-slate-200 disabled:text-slate-400 dark:bg-primary-600 dark:hover:bg-primary-500 dark:disabled:bg-slate-800 dark:disabled:text-slate-600"
        >
          {sending ? <Loader2 className="size-4 animate-spin" aria-hidden /> : <ArrowUp className="size-4" aria-hidden />}
        </button>
      </div>
    </form>
  );

  const sidebarContent = (
    <div className="flex h-full min-h-0 flex-col bg-slate-50/90 dark:bg-slate-950/60">
      <div className="flex items-center gap-2 p-3">
        <button
          type="button"
          onClick={startNewChat}
          disabled={locked}
          className="inline-flex min-h-10 flex-1 items-center gap-2 rounded-xl bg-white px-3 text-sm font-medium text-slate-800 shadow-xs ring-1 ring-slate-200/80 transition-colors hover:bg-slate-100 disabled:opacity-50 dark:bg-slate-900 dark:text-slate-100 dark:ring-slate-700 dark:hover:bg-slate-800"
        >
          <SquarePen className="size-4 shrink-0 text-primary-600" aria-hidden />
          <span className="truncate">发起新对话</span>
        </button>
      </div>
      <div className="px-4 pb-1.5 pt-1 text-xs font-medium text-slate-400">历史对话</div>
      <div className="min-h-0 flex-1 overflow-y-auto px-2 pb-3">
        {listLoading && <p role="status" className="px-2 py-2 text-xs text-slate-500">加载会话中…</p>}
        {listError && (
          <div className="space-y-2 px-2 py-2">
            <p role="alert" className="text-xs text-red-700 dark:text-red-300">{listError}</p>
            <button type="button" className={secondary} onClick={() => setListRevision(value => value + 1)}>重新加载</button>
          </div>
        )}
        {!listLoading && !listError && sessions.length === 0 && (
          <p className="px-2 py-2 text-xs text-slate-400">暂无历史对话</p>
        )}
        <ul className="space-y-1">
          {sessions.map(session => {
            const isCurrent = selectedId === session.id;
            return (
              <li
                key={session.id}
                className={`group flex min-w-0 items-center gap-1 rounded-xl transition-colors ${isCurrent ? 'bg-primary-50/90 text-primary-700 dark:bg-slate-800 dark:text-primary-200' : 'text-slate-700 hover:bg-slate-200/60 dark:text-slate-300 dark:hover:bg-slate-800/70'}`}
              >
                <button
                  type="button"
                  disabled={locked}
                  aria-current={isCurrent ? 'page' : undefined}
                  onClick={() => selectSession(session.id)}
                  className="flex min-h-10 min-w-0 flex-1 items-center px-3 text-left text-sm disabled:opacity-50"
                >
                  <span className={`truncate ${isCurrent ? 'font-medium' : ''}`} title={session.title}>{session.title}</span>
                </button>
                <div className={`flex shrink-0 items-center pr-1 ${isCurrent ? 'opacity-100' : 'opacity-0 group-hover:opacity-100 focus-within:opacity-100'}`}>
                  <button
                    type="button"
                    disabled={locked}
                    onClick={() => openDialog('rename', session)}
                    aria-label={`重命名 ${session.title}`}
                    title="重命名"
                    className="inline-flex size-8 items-center justify-center rounded-lg text-slate-400 hover:bg-white/80 hover:text-slate-700 disabled:opacity-50 dark:hover:bg-slate-700 dark:hover:text-slate-100"
                  >
                    <Pencil className="size-3.5" aria-hidden />
                  </button>
                  <button
                    type="button"
                    disabled={locked}
                    onClick={() => openDialog('delete', session)}
                    aria-label={`删除 ${session.title}`}
                    title="删除"
                    className="inline-flex size-8 items-center justify-center rounded-lg text-slate-400 hover:bg-white/80 hover:text-red-600 disabled:opacity-50 dark:hover:bg-slate-700 dark:hover:text-red-300"
                  >
                    <Trash2 className="size-3.5" aria-hidden />
                  </button>
                </div>
              </li>
            );
          })}
        </ul>
      </div>
    </div>
  );

  return (
    <section
      aria-label={titles[role]}
      className="relative mx-auto flex h-[calc(100dvh-5rem)] min-h-[26rem] w-full max-w-7xl overflow-hidden rounded-2xl border border-slate-200/80 bg-white shadow-xs dark:border-slate-700/80 dark:bg-slate-900 sm:h-[calc(100dvh-7rem)] lg:h-[calc(100dvh-8.5rem)]"
    >
      {/* 左侧历史对话栏（可折叠） */}
      {sidebarOpen && (
        <aside aria-label="助手会话" className="w-64 shrink-0 border-r border-slate-200/80 dark:border-slate-800">
          {sidebarContent}
        </aside>
      )}

      {/* 主对话区域 */}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex min-h-12 shrink-0 items-center justify-between gap-2 border-b border-slate-100 px-4 py-2 dark:border-slate-800">
          <div className="flex min-w-0 items-center gap-2">
            <button
              type="button"
              onClick={() => setSidebarOpen(open => !open)}
              aria-label={sidebarOpen ? '收起历史对话' : '展开历史对话'}
              title={sidebarOpen ? '收起历史对话' : '展开历史对话'}
              className="inline-flex size-9 shrink-0 items-center justify-center rounded-xl text-slate-500 hover:bg-slate-100 dark:hover:bg-slate-800"
            >
              <PanelLeft className="size-4" aria-hidden />
            </button>
            <h1 className="flex min-w-0 items-center gap-2 text-sm font-semibold text-slate-800 dark:text-slate-100">
              <Sparkles className="size-4 shrink-0 text-primary-600" aria-hidden />
              <span className="truncate">{active ? active.session.title : titles[role]}</span>
            </h1>
          </div>
          <div className="flex shrink-0 items-center gap-1">
            {active && (
              <>
                <button
                  type="button"
                  disabled={locked}
                  onClick={() => openDialog('rename', active.session)}
                  aria-label="重命名当前会话"
                  title="重命名会话"
                  className="inline-flex size-9 items-center justify-center rounded-xl text-slate-500 hover:bg-slate-100 disabled:opacity-50 dark:hover:bg-slate-800"
                >
                  <Pencil className="size-4" aria-hidden />
                </button>
                <button
                  type="button"
                  disabled={locked}
                  onClick={() => openDialog('delete', active.session)}
                  aria-label="删除当前会话"
                  title="删除会话"
                  className="inline-flex size-9 items-center justify-center rounded-xl text-slate-500 hover:bg-slate-100 hover:text-red-600 disabled:opacity-50 dark:hover:bg-slate-800 dark:hover:text-red-300"
                >
                  <Trash2 className="size-4" aria-hidden />
                </button>
              </>
            )}
            <button type="button" className={secondary} onClick={() => { setMemoryOpen(true); void loadMemories(); }}>
              <Brain className="size-4" aria-hidden />AI 记忆
            </button>
          </div>
        </header>

        {isNewChatView ? (
          /* 新对话居中欢迎态（类图一） */
          <div className="flex min-h-0 flex-1 flex-col items-center justify-center overflow-y-auto px-4 py-8 sm:px-6">
            <div className="w-full max-w-2xl space-y-6">
              <div className="space-y-2 text-center">
                <h2 className="text-2xl font-semibold tracking-tight text-slate-900 dark:text-white sm:text-3xl">
                  {greetings[role]}
                </h2>
              </div>
              {error && (
                <p role="alert" className="text-center text-sm text-red-700 dark:text-red-300">{error}</p>
              )}
              {composer}
              <div className="flex flex-col items-start gap-1.5 pt-1 sm:items-center">
                {roleExamples.map(({ icon: Icon, label, question }) => (
                  <button
                    key={label}
                    type="button"
                    disabled={locked}
                    onClick={() => void submit(question)}
                    className="inline-flex min-h-10 max-w-full items-center gap-2.5 rounded-xl px-3 py-2 text-left text-sm text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 disabled:opacity-50 dark:text-slate-300 dark:hover:bg-slate-800 dark:hover:text-white"
                  >
                    <Icon className="size-4 shrink-0 text-primary-600" aria-hidden />
                    <span className="[overflow-wrap:anywhere]">{label}</span>
                  </button>
                ))}
              </div>
            </div>
          </div>
        ) : (
          /* 已有消息 / 历史对话态（类图二 & 图三） */
          <>
            <div
              aria-label="对话消息"
              aria-live="polite"
              className="min-h-0 flex-1 overflow-y-auto px-3 py-5 sm:px-6"
            >
              <div className="mx-auto w-full max-w-3xl space-y-6">
                {detailLoading && <p role="status" className="text-sm text-slate-500">加载对话中…</p>}
                {detailError && (
                  <div className="space-y-2">
                    <p role="alert" className="text-sm text-red-700 dark:text-red-300">{detailError}</p>
                    <button type="button" className={secondary} onClick={() => setDetailRevision(value => value + 1)}>
                      重新加载对话
                    </button>
                  </div>
                )}
                {active && active.turns.length === 0 && !active.pendingInterrupt && !sending && (
                  <div className="space-y-4 py-8 text-center">
                    <p className="text-lg font-medium text-slate-800 dark:text-slate-100">{greetings[role]}</p>
                    <div className="flex flex-wrap justify-center gap-2">
                      {roleExamples.map(({ icon: Icon, label, question }) => (
                        <button
                          key={label}
                          type="button"
                          disabled={locked}
                          onClick={() => void submit(question)}
                          className="inline-flex min-h-10 items-center gap-2 rounded-xl border border-slate-200 bg-slate-50/70 px-3 py-2 text-sm text-slate-700 hover:bg-slate-100 disabled:opacity-50 dark:border-slate-700 dark:bg-slate-800/60 dark:text-slate-200 dark:hover:bg-slate-800"
                        >
                          <Icon className="size-4 shrink-0 text-primary-600" aria-hidden />
                          <span className="text-left [overflow-wrap:anywhere]">{label}</span>
                        </button>
                      ))}
                    </div>
                  </div>
                )}

                {active?.turns.map(turn => (
                  <div key={turn.turnNumber} className="space-y-4">
                    <p className={userBubble}>{turn.question}</p>
                    <div className="min-w-0 space-y-2 text-sm [overflow-wrap:anywhere]">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="inline-flex items-center gap-1.5 font-semibold text-slate-800 dark:text-slate-100">
                          <Sparkles className="size-3.5 text-primary-600" aria-hidden />
                          {titles[role]}
                        </span>
                        {turn.intent && intentLabels[turn.intent] && (
                          <span className="rounded-full bg-primary-50 px-2 py-0.5 text-xs text-primary-700 dark:bg-slate-800 dark:text-primary-200">
                            {intentLabels[turn.intent]}
                          </span>
                        )}
                      </div>
                      <div className="prose prose-sm prose-slate max-w-none overflow-x-auto leading-relaxed dark:prose-invert">
                        <ReactMarkdown>{turn.answer}</ReactMarkdown>
                      </div>
                      <AssistantTurnCards cards={turn.cards ?? []} />
                    </div>
                  </div>
                ))}

                {active?.pendingInterrupt && (
                  <div className="space-y-4">
                    <p className={userBubble}>{active.pendingInterrupt.question}</p>
                    <PendingInterruptCard
                      key={`${active.session.id}:${active.pendingInterrupt.expectedTurnCount}`}
                      pending={active.pendingInterrupt}
                      busy={locked}
                      onDecision={decision => void runStream(active, active.pendingInterrupt!.question, decision)}
                    />
                  </div>
                )}

                {sending && (preview.stage || preview.text) && (
                  <div className="space-y-3">
                    {preview.question && !active?.pendingInterrupt && (
                      <p className={userBubble}>{preview.question}</p>
                    )}
                    <p role="status" className="flex items-center gap-2 text-sm text-slate-500 dark:text-slate-400">
                      <Loader2 className="size-4 shrink-0 animate-spin text-primary-600" aria-hidden />
                      {preview.stage || '正在生成回复…'}
                    </p>
                    {preview.text && (
                      <div className="prose prose-sm prose-slate max-w-none overflow-x-auto leading-relaxed [overflow-wrap:anywhere] dark:prose-invert">
                        <ReactMarkdown>{preview.text}</ReactMarkdown>
                      </div>
                    )}
                  </div>
                )}
                <span ref={lastReply} />
              </div>
            </div>

            <div className="shrink-0 px-3 pb-3 pt-1 sm:px-6 sm:pb-4">
              <div className="mx-auto w-full max-w-3xl space-y-2">
                {error && (
                  <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950/50 dark:text-red-300">
                    <p role="alert" className="min-w-0 [overflow-wrap:anywhere]">{error}</p>
                    {active && (
                      <button
                        type="button"
                        className="shrink-0 text-xs font-medium underline"
                        onClick={() => { setError(''); setDetailRevision(value => value + 1); }}
                      >
                        刷新消息
                      </button>
                    )}
                  </div>
                )}
                {composer}
                <p className="text-center text-xs text-slate-400">
                  AI 生成内容仅供参考，岗位与面试以平台实际信息为准
                </p>
              </div>
            </div>
          </>
        )}
      </div>

      <Modal
        open={dialog !== null}
        title={dialog === 'rename' ? '重命名会话' : '删除会话'}
        onClose={() => { setDialog(null); setDialogTarget(null); }}
        busy={busy}
      >
        <form onSubmit={saveSession} className="space-y-3">
          {dialog === 'rename' ? (
            <div>
              <label htmlFor="assistant-title" className="mb-1 block text-sm font-medium">会话名称</label>
              <input
                id="assistant-title"
                className={field}
                value={title}
                onChange={event => setTitle(event.target.value)}
                maxLength={80}
                autoFocus
              />
            </div>
          ) : (
            <p className="text-sm [overflow-wrap:anywhere]">删除「{dialogTarget?.title}」及其全部消息？</p>
          )}
          {dialogError && <p role="alert" className="text-sm text-red-700 dark:text-red-300">{dialogError}</p>}
          <div className="flex flex-wrap justify-end gap-2">
            <button
              type="button"
              disabled={busy}
              className={secondary}
              onClick={() => { setDialog(null); setDialogTarget(null); }}
            >
              取消
            </button>
            <button
              type="submit"
              disabled={busy || (dialog === 'rename' && !title.trim())}
              className={dialog === 'delete' ? danger : primary}
            >
              {dialog === 'rename' ? '保存' : '确认删除'}
            </button>
          </div>
        </form>
      </Modal>
      <Modal open={memoryOpen} title="AI 记忆" onClose={() => setMemoryOpen(false)} busy={memoryBusy}>
        <div className="max-h-[65dvh] space-y-3 overflow-y-auto">
          {memoryBusy && <p role="status" className="text-sm text-slate-500">加载中…</p>}
          {memoryError && <p role="alert" className="text-sm text-red-600">{memoryError}</p>}
          {!memoryBusy && !memoryError && !memoryEnabled && <p className="text-sm text-slate-600 dark:text-slate-300">长期记忆尚未启用。</p>}
          {memoryEnabled && memoryItems.length === 0 && !memoryBusy && <p className="text-sm text-slate-500">目前没有已保存的记忆。</p>}
          {memoryItems.map(item => (
            <article key={item.key} className="flex min-w-0 flex-wrap items-start justify-between gap-3 rounded-xl border border-slate-200 p-3 dark:border-slate-700">
              <p className="min-w-0 flex-1 whitespace-pre-wrap text-sm [overflow-wrap:anywhere]">{item.text}</p>
              <button type="button" className={secondary} disabled={memoryBusy} onClick={() => void removeMemory(item.key)}>
                <Trash2 className="size-4" aria-hidden />删除
              </button>
            </article>
          ))}
        </div>
      </Modal>
    </section>
  );
}
