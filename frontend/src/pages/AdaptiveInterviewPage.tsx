import { useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { interviewApi } from '../api/interview';
import type { AdaptiveDetail, AdaptiveStreamHandlers } from '../types/interview';

interface Props {
  resumeText: string;
  resumeId?: number;
  sessionIdToResume?: string;
  requestId?: string;
  initialConfig?: { skillId?: string; difficulty?: string; jdText?: string; mode?: 'STATIC' | 'ADAPTIVE' };
  onBack: () => void;
  onSessionCreated?: (id: string) => void;
  onInterviewComplete: () => void;
}

type PendingTurn = { expectedTurn: number; turnId: string; answer: string; finish: boolean };
type CheckpointDetail = AdaptiveDetail & { processing?: boolean; waitingForAnswer?: boolean; lastTurnId?: string };

function storedTurn(sessionId: string): PendingTurn | null {
  try {
    const value = JSON.parse(sessionStorage.getItem('adaptive-turn-' + sessionId) ?? 'null');
    return value && Number.isInteger(value.expectedTurn) && value.expectedTurn >= 0 && typeof value.turnId === 'string'
      && value.turnId.length > 0 && typeof value.answer === 'string' && typeof value.finish === 'boolean' ? value : null;
  } catch { return null; }
}

function saveTurn(sessionId: string, value: PendingTurn | null) {
  try {
    const key = 'adaptive-turn-' + sessionId;
    if (value) sessionStorage.setItem(key, JSON.stringify(value));
    else sessionStorage.removeItem(key);
  } catch { /* 浏览器禁用存储时仍可使用当前页面的幂等键重试。 */ }
}

export default function AdaptiveInterviewPage({ resumeText, resumeId, sessionIdToResume, requestId, initialConfig, onBack, onSessionCreated, onInterviewComplete }: Props) {
  const [detail, setDetail] = useState<AdaptiveDetail | null>(null);
  const [answer, setAnswer] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [feedback, setFeedback] = useState<AdaptiveDetail['feedback']>(null);
  const started = useRef(false);
  const inFlight = useRef(false);
  const [stableRequestId] = useState(() => requestId ?? crypto.randomUUID());
  const announcedSession = useRef('');
  const [ready, setReady] = useState(false);
  const [hasPendingTurn, setHasPendingTurn] = useState(false);
  const navigate = useNavigate();
  const pendingTurn = useRef<PendingTurn | null>(null);
  const [streamText, setStreamText] = useState('');

  const handlers = (): AdaptiveStreamHandlers => ({
      onQuestion: question => {
        setStreamText('');
      setDetail(current => current ? { ...current, sessionId: question.sessionId || current.sessionId,
        question: question.question, focus: question.topic, questionKind: question.kind as AdaptiveDetail['questionKind'],
        turn: question.turn, status: 'WAITING' } : ({ sessionId: question.sessionId, mode: 'ADAPTIVE',
          status: 'WAITING', topics: question.topic ? [question.topic] : [], topicIndex: 0,
          question: question.question, focus: question.topic, questionKind: question.kind as AdaptiveDetail['questionKind'],
          history: [], turn: question.turn }));
    },
    onFeedback: value => setFeedback(value),
    onReport: report => setDetail(current => current ? { ...current, status: 'COMPLETED', report } : current),
    onDone: value => {
      setDetail(value); setFeedback(value.feedback ?? null); setStreamText('');
      setReady(true);
      if (!sessionIdToResume && announcedSession.current !== value.sessionId) {
        announcedSession.current = value.sessionId;
        onSessionCreated?.(value.sessionId);
      }
    },
    onChunk: text => setStreamText(current => current + text),
  });

  const loadInterview = async () => {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true); setLoading(true); setReady(false); setError(''); setStreamText('');
    try {
      if (sessionIdToResume) {
        const value: CheckpointDetail = await interviewApi.adaptiveDetail(sessionIdToResume);
        setDetail(value); setFeedback(value.feedback ?? null);
        const waiting = !value.processing && value.waitingForAnswer !== false;
        let saved = pendingTurn.current ?? storedTurn(value.sessionId);
        if (saved && (value.status === 'COMPLETED' || waiting &&
            (value.turn > saved.expectedTurn || value.lastTurnId === saved.turnId))) {
          saved = null; saveTurn(value.sessionId, null);
        }
        pendingTurn.current = saved; setHasPendingTurn(Boolean(saved)); setAnswer(saved?.answer ?? '');
        setReady(value.status === 'COMPLETED' || waiting && Boolean(value.question));
      } else {
        await interviewApi.streamAdaptiveCreate({ skillId: initialConfig?.skillId ?? 'java-backend',
          difficulty: initialConfig?.difficulty ?? 'mid', resumeId, resumeText, jobDescription: initialConfig?.jdText,
          requestId: stableRequestId }, handlers());
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : sessionIdToResume ? '恢复动态面试失败，请重试' : '创建动态面试失败');
    } finally {
      inFlight.current = false; setBusy(false); setLoading(false);
    }
  };

  useEffect(() => {
    if (started.current) return;
    started.current = true;
    void loadInterview();
    // 首次挂载仅创建一次；续面通过 sessionIdToResume 加载 checkpoint。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const submit = async (finish = false) => {
    if (!detail || inFlight.current || detail.status === 'COMPLETED') return;
    let saved = pendingTurn.current ?? storedTurn(detail.sessionId);
    if (!saved && (!ready || (!finish && !answer.trim()))) return;
    inFlight.current = true;
    setBusy(true); setError(''); setStreamText('');
    try {
      if (!saved) saved = { expectedTurn: detail.turn, turnId: crypto.randomUUID().replace(/-/g, ''), answer: answer.trim(), finish };
      pendingTurn.current = saved; setHasPendingTurn(true); saveTurn(detail.sessionId, saved);
      await interviewApi.streamAdaptiveTurn(detail.sessionId, saved, handlers());
      pendingTurn.current = null; setHasPendingTurn(false); saveTurn(detail.sessionId, null); setAnswer('');
    } catch (err) {
      setError(err instanceof Error ? err.message : '提交回答失败');
    } finally { inFlight.current = false; setBusy(false); }
  };

  if (!detail) return <main aria-busy={busy || loading} className="mx-auto w-full max-w-3xl space-y-4 p-4 [overflow-wrap:anywhere]">
    <h1 className="text-lg font-bold">AI 动态追问面试</h1>
    {(busy || loading) && <p role="status" className="text-slate-500">正在准备动态面试…</p>}
    {streamText && <p role="status" className="whitespace-pre-wrap rounded-xl bg-primary-50 p-4 dark:bg-primary-900/20">{streamText}</p>}
    {error && <><p role="alert" className="text-red-600">{error}</p><div className="flex flex-wrap gap-2">
      <button type="button" disabled={busy} onClick={() => void loadInterview()} className="rounded-lg bg-primary-600 px-4 py-2 text-white disabled:opacity-50">重试</button>
      <button type="button" onClick={onBack} className="rounded-lg bg-slate-200 px-4 py-2">返回</button></div></>}
  </main>;
  const history = detail.history ?? [];
  return <main aria-busy={busy} className="mx-auto flex w-full max-w-4xl min-w-0 flex-col gap-4 p-3 [overflow-wrap:anywhere] sm:p-5">
    <header className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-slate-200 bg-white p-4 dark:border-slate-700 dark:bg-slate-800">
      <div className="min-w-0 flex-1"><h1 className="text-lg font-bold text-slate-900 dark:text-white">AI 动态追问面试</h1>
        <p className="text-sm text-slate-500">考点 {Math.min(detail.topicIndex + 1, detail.topics.length)} / {detail.topics.length} · {detail.focus}</p></div>
      <button type="button" onClick={() => navigate(-1)} className="rounded-lg px-3 py-2 text-sm text-slate-600 hover:bg-slate-100 dark:text-slate-200 dark:hover:bg-slate-700">离开</button>
    </header>
    {error && <p role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-700 dark:bg-red-950/30 dark:text-red-200">{error}</p>}
    {!ready && detail.status !== 'COMPLETED' && <div className="flex flex-wrap items-center gap-2 text-sm">
      <p>{busy ? '正在恢复面试状态…' : hasPendingTurn ? '本轮可能仍在服务端处理，可刷新状态后安全重试。' : '面试尚未准备完成，请重试恢复。'}</p>
      {!busy && <button type="button" onClick={() => void loadInterview()} className="rounded-lg bg-primary-600 px-4 py-2 text-white">刷新状态并重试</button>}</div>}
    {streamText && <p role="status" className="min-w-0 whitespace-pre-wrap rounded-xl bg-primary-50 p-4 text-sm [overflow-wrap:anywhere] dark:bg-primary-900/20">{streamText}</p>}
    <section className="space-y-3 rounded-2xl border border-slate-200 bg-white p-4 sm:p-6 dark:border-slate-700 dark:bg-slate-800">
      {history.map((turn, index) => <article key={index} className="space-y-2 border-b border-slate-100 pb-3 dark:border-slate-700">
        <p className="font-medium text-slate-800 dark:text-slate-100">{turn.question}</p><p className="whitespace-pre-wrap text-sm text-slate-600 dark:text-slate-300">{turn.answer}</p>
        <p className="text-xs text-primary-600">{turn.feedback}</p></article>)}
      {detail.question && <div className="rounded-xl bg-primary-50 p-4 dark:bg-primary-900/20"><p className="mb-1 text-xs font-semibold uppercase text-primary-700 dark:text-primary-300">{detail.questionKind === 'hint' ? '启发提示' : detail.questionKind === 'followup' ? '深入追问' : '主问题'}</p><p className="font-medium text-slate-900 dark:text-white">{detail.question}</p></div>}
      {feedback && <div className="rounded-xl bg-emerald-50 p-4 text-sm text-emerald-900 dark:bg-emerald-900/20 dark:text-emerald-100"><p>{feedback.feedback}</p><p className="mt-1">本轮评分：{feedback.score}/100</p>{feedback.gaps?.length ? <p className="mt-1">待补充：{feedback.gaps.join('、')}</p> : null}</div>}
    </section>
    {detail.status !== 'COMPLETED' ? <section className="space-y-3 rounded-2xl border border-slate-200 bg-white p-4 dark:border-slate-700 dark:bg-slate-800">
      <textarea value={answer} onChange={event => setAnswer(event.target.value)} rows={5} disabled={busy || !ready || hasPendingTurn} placeholder="输入你的回答…" className="w-full min-w-0 resize-y rounded-xl border border-slate-300 bg-transparent p-3 text-sm outline-none focus:border-primary-500 disabled:opacity-60 dark:border-slate-600" />
      <div className="flex flex-wrap justify-end gap-2"><button type="button" disabled={busy || !ready || hasPendingTurn} onClick={() => void submit(true)} className="min-w-0 rounded-lg border border-slate-300 px-4 py-2 text-sm disabled:opacity-50 dark:border-slate-600">提前交卷</button><button type="button" disabled={busy || !ready || (!hasPendingTurn && !answer.trim())} onClick={() => void submit()} className="min-w-0 rounded-lg bg-primary-600 px-5 py-2 text-sm font-medium text-white disabled:opacity-50">{busy ? '处理中…' : hasPendingTurn ? '重试本轮' : '提交回答'}</button></div>
    </section> : <section className="rounded-2xl border border-slate-200 bg-white p-5 dark:border-slate-700 dark:bg-slate-800"><h2 className="font-semibold">面试报告已生成</h2>{detail.report && <><p className="mt-2">综合评分：{detail.report.overallScore}/100</p><p className="mt-2 text-sm">{detail.report.overallFeedback}</p><button onClick={onInterviewComplete} className="mt-4 rounded-lg bg-primary-600 px-4 py-2 text-sm text-white">查看完整报告</button></>}</section>}
  </main>;
}

