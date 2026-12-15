import { useEffect, useRef, useState } from 'react';
import { ChevronDown, ChevronUp, LoaderCircle, Send, Sparkles } from 'lucide-react';
import { interviewApi } from '../api/interview';
import ConfirmDialog from '../components/ConfirmDialog';
import InterviewMessageBubble from '../components/InterviewMessageBubble';
import InterviewPageHeader from '../components/InterviewPageHeader';
import type { AdaptiveDetail, AdaptiveStreamHandlers } from '../types/interview';

interface Props {
  resumeText: string;
  resumeId?: number;
  sessionIdToResume?: string;
  requestId?: string;
  initialConfig?: {
    skillId?: string;
    difficulty?: string;
    jdText?: string;
    mode?: 'STATIC' | 'ADAPTIVE';
  };
  onBack: () => void;
  onSessionCreated?: (id: string) => void;
  onInterviewComplete: () => void;
}

type PendingTurn = {
  expectedTurn: number;
  turnId: string;
  answer: string;
  finish: boolean;
};

type CheckpointDetail = AdaptiveDetail & {
  processing?: boolean;
  waitingForAnswer?: boolean;
  lastTurnId?: string;
};

type InFlightTurn = {
  question: string;
  topic: string;
  kind: AdaptiveDetail['questionKind'];
  answer: string;
};

type TurnReviewData = {
  score: number;
  feedback: string;
  strengths?: string[];
  gaps?: string[];
};

const KIND_LABELS: Record<AdaptiveDetail['questionKind'], string> = {
  main: '主问题',
  followup: '深入追问',
  hint: '启发提示',
};

const KIND_BADGE_CLASSES: Record<AdaptiveDetail['questionKind'], string> = {
  main: 'bg-primary-100 text-primary-800 dark:bg-primary-900/40 dark:text-primary-200',
  followup: 'bg-violet-100 text-violet-800 dark:bg-violet-900/40 dark:text-violet-200',
  hint: 'bg-amber-100 text-amber-800 dark:bg-amber-900/40 dark:text-amber-200',
};

function storedTurn(sessionId: string): PendingTurn | null {
  try {
    const value = JSON.parse(sessionStorage.getItem('adaptive-turn-' + sessionId) ?? 'null');
    return value
      && Number.isInteger(value.expectedTurn)
      && value.expectedTurn >= 0
      && typeof value.turnId === 'string'
      && value.turnId.length > 0
      && typeof value.answer === 'string'
      && typeof value.finish === 'boolean'
      ? value
      : null;
  } catch {
    return null;
  }
}

function saveTurn(sessionId: string, value: PendingTurn | null) {
  try {
    const key = 'adaptive-turn-' + sessionId;
    if (value) sessionStorage.setItem(key, JSON.stringify(value));
    else sessionStorage.removeItem(key);
  } catch {
    // 浏览器禁用存储时仍可在当前页面使用幂等键安全重试。
  }
}

function AdaptiveTurnReviewToggle({ review }: { review: TurnReviewData }) {
  const [expanded, setExpanded] = useState(false);
  const strengths = review.strengths ?? [];
  const gaps = review.gaps ?? [];
  const scoreTone = review.score >= 80
    ? 'bg-emerald-100 text-emerald-800 dark:bg-emerald-900/40 dark:text-emerald-200'
    : review.score >= 60
      ? 'bg-primary-100 text-primary-800 dark:bg-primary-900/40 dark:text-primary-200'
      : 'bg-amber-100 text-amber-800 dark:bg-amber-900/40 dark:text-amber-200';

  return (
    <div className="sm:pl-11">
      <button
        type="button"
        aria-expanded={expanded}
        onClick={() => setExpanded(current => !current)}
        className="flex w-full flex-wrap items-center gap-2 rounded-xl border border-slate-200 bg-slate-50 px-3 py-2 text-left text-sm text-slate-600 transition-colors hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-800/70 dark:text-slate-300 dark:hover:bg-slate-700"
      >
        <Sparkles className="size-4 shrink-0 text-primary-600 dark:text-primary-400" aria-hidden />
        <span className="font-medium text-slate-700 dark:text-slate-200">实时评价</span>
        <span className={`rounded-full px-2 py-0.5 text-xs font-semibold ${scoreTone}`}>
          {review.score} 分
        </span>
        <span className="min-w-0 flex-1 truncate text-xs text-slate-500 dark:text-slate-400">
          {gaps.length > 0 ? `待补充 ${gaps.length} 项` : '要点完整'}
        </span>
        <span className="inline-flex shrink-0 items-center gap-1 text-xs font-medium text-primary-600 dark:text-primary-400">
          {expanded ? '收起' : '查看详情'}
          {expanded ? <ChevronUp className="size-4" aria-hidden /> : <ChevronDown className="size-4" aria-hidden />}
        </span>
      </button>

      {expanded && (
        <div className="mt-2 space-y-2.5 rounded-xl border border-slate-200 bg-white p-3.5 text-sm leading-relaxed dark:border-slate-700 dark:bg-slate-800">
          <p className="whitespace-pre-wrap text-slate-700 dark:text-slate-200">{review.feedback}</p>
          {strengths.length > 0 && (
            <div>
              <p className="mb-1 text-xs font-semibold text-emerald-700 dark:text-emerald-300">亮点</p>
              <ul className="list-inside list-disc space-y-0.5 text-xs text-slate-600 dark:text-slate-300">
                {strengths.map((item, idx) => <li key={idx}>{item}</li>)}
              </ul>
            </div>
          )}
          {gaps.length > 0 && (
            <div>
              <p className="mb-1 text-xs font-semibold text-amber-700 dark:text-amber-300">待补充</p>
              <ul className="list-inside list-disc space-y-0.5 text-xs text-slate-600 dark:text-slate-300">
                {gaps.map((item, idx) => <li key={idx}>{item}</li>)}
              </ul>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

export default function AdaptiveInterviewPage({
  resumeText,
  resumeId,
  sessionIdToResume,
  requestId,
  initialConfig,
  onBack,
  onSessionCreated,
  onInterviewComplete,
}: Props) {
  const [detail, setDetail] = useState<AdaptiveDetail | null>(null);
  const [answer, setAnswer] = useState('');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [streamText, setStreamText] = useState('');
  const [inFlightTurn, setInFlightTurn] = useState<InFlightTurn | null>(null);
  const [liveFeedback, setLiveFeedback] = useState<TurnReviewData | null>(null);
  const [ready, setReady] = useState(false);
  const [hasPendingTurn, setHasPendingTurn] = useState(false);
  const [confirmFinish, setConfirmFinish] = useState(false);

  const started = useRef(false);
  const inFlight = useRef(false);
  const announcedSession = useRef('');
  const pendingTurn = useRef<PendingTurn | null>(null);
  const bottomRef = useRef<HTMLDivElement>(null);
  const [stableRequestId] = useState(() => requestId ?? crypto.randomUUID());

  const handlers = (): AdaptiveStreamHandlers => ({
    onQuestion: question => {
      setStreamText('');
      setDetail(current => (current ? {
        ...current,
        sessionId: question.sessionId || current.sessionId,
        question: question.question,
        focus: question.topic,
        questionKind: question.kind as AdaptiveDetail['questionKind'],
        turn: question.turn,
        status: 'WAITING',
      } : {
        sessionId: question.sessionId,
        mode: 'ADAPTIVE',
        status: 'WAITING',
        topics: question.topic ? [question.topic] : [],
        topicIndex: 0,
        question: question.question,
        focus: question.topic,
        questionKind: question.kind as AdaptiveDetail['questionKind'],
        history: [],
        turn: question.turn,
      }));
    },
    onFeedback: value => setLiveFeedback(value),
    onReport: report => setDetail(current => (current ? { ...current, status: 'COMPLETED', report } : current)),
    onDone: value => {
      setDetail(value);
      setStreamText('');
      setInFlightTurn(null);
      setLiveFeedback(null);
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
    setBusy(true);
    setLoading(true);
    setReady(false);
    setError('');
    setStreamText('');
    try {
      if (sessionIdToResume) {
        const value: CheckpointDetail = await interviewApi.adaptiveDetail(sessionIdToResume);
        setDetail(value);
        const waiting = !value.processing && value.waitingForAnswer !== false;
        let saved = pendingTurn.current ?? storedTurn(value.sessionId);
        if (saved && (value.status === 'COMPLETED'
          || (waiting && (value.turn > saved.expectedTurn || value.lastTurnId === saved.turnId)))) {
          saved = null;
          saveTurn(value.sessionId, null);
        }
        pendingTurn.current = saved;
        setHasPendingTurn(Boolean(saved));
        setAnswer(saved?.answer ?? '');
        setReady(value.status === 'COMPLETED' || (waiting && Boolean(value.question)));
      } else {
        await interviewApi.streamAdaptiveCreate({
          skillId: initialConfig?.skillId ?? 'java-backend',
          difficulty: initialConfig?.difficulty ?? 'mid',
          resumeId,
          ...(!resumeId ? { resumeText } : {}),
          jobDescription: initialConfig?.jdText,
          requestId: stableRequestId,
        }, handlers());
      }
    } catch (err) {
      setError(err instanceof Error
        ? err.message
        : sessionIdToResume ? '恢复动态面试失败，请重试' : '创建动态面试失败');
    } finally {
      inFlight.current = false;
      setBusy(false);
      setLoading(false);
    }
  };

  useEffect(() => {
    if (started.current) return;
    started.current = true;
    void loadInterview();
    // 首次挂载仅创建一次；续面通过 sessionIdToResume 加载 checkpoint。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'end' });
  }, [detail?.history.length, detail?.question, streamText, inFlightTurn, liveFeedback, busy]);

  const submit = async (finish = false) => {
    if (!detail || inFlight.current || detail.status === 'COMPLETED') return;
    let saved = pendingTurn.current ?? storedTurn(detail.sessionId);
    if (!saved && (!ready || (!finish && !answer.trim()))) return;

    inFlight.current = true;
    setBusy(true);
    setError('');
    setStreamText('');
    setLiveFeedback(null);

    if (!saved) {
      saved = {
        expectedTurn: detail.turn,
        turnId: crypto.randomUUID().replace(/-/g, ''),
        answer: answer.trim(),
        finish,
      };
    }

    if (!saved.finish && detail.question) {
      setInFlightTurn({
        question: detail.question,
        topic: detail.focus,
        kind: detail.questionKind,
        answer: saved.answer,
      });
    }

    try {
      pendingTurn.current = saved;
      setHasPendingTurn(true);
      saveTurn(detail.sessionId, saved);
      await interviewApi.streamAdaptiveTurn(detail.sessionId, saved, handlers());
      pendingTurn.current = null;
      setHasPendingTurn(false);
      saveTurn(detail.sessionId, null);
      setAnswer('');
    } catch (err) {
      setInFlightTurn(null);
      setLiveFeedback(null);
      setError(err instanceof Error ? err.message : '提交回答失败');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  if (!detail && !streamText) {
    return (
      <div className="flex min-h-[50vh] items-center justify-center px-4">
        <div className="text-center">
          {(busy || loading) ? (
            <>
              <LoaderCircle className="mx-auto mb-4 size-10 animate-spin text-primary-500" aria-hidden />
              <p role="status" className="text-slate-500 dark:text-slate-400">
                {sessionIdToResume ? '正在恢复动态面试…' : '正在规划考点并准备首道面试题…'}
              </p>
            </>
          ) : (
            <>
              <p role="alert" className="mb-4 text-red-600 dark:text-red-400">
                {error || '动态面试暂不可用'}
              </p>
              <div className="flex flex-wrap justify-center gap-3">
                <button
                  type="button"
                  onClick={() => void loadInterview()}
                  className="rounded-xl bg-primary-600 px-5 py-2.5 text-sm font-medium text-white hover:bg-primary-700"
                >
                  重试
                </button>
                <button
                  type="button"
                  onClick={onBack}
                  className="rounded-xl bg-slate-200 px-5 py-2.5 text-sm font-medium text-slate-700 hover:bg-slate-300 dark:bg-slate-700 dark:text-slate-200 dark:hover:bg-slate-600"
                >
                  返回
                </button>
              </div>
            </>
          )}
        </div>
      </div>
    );
  }

  const history = detail?.history ?? [];
  const topicCount = detail?.topics.length ?? 0;
  const currentTopicNumber = topicCount ? Math.min((detail?.topicIndex ?? 0) + 1, topicCount) : 0;
  const progress = topicCount
    ? (detail?.status === 'COMPLETED' ? 100 : Math.round((currentTopicNumber / topicCount) * 100))
    : 0;
  const currentKind = detail?.questionKind ?? 'main';
  const nextQuestionArrived = Boolean(
    inFlightTurn
    && detail?.question
    && detail.status !== 'COMPLETED'
    && detail.question !== inFlightTurn.question,
  );

  return (
    <div className="min-w-0 px-3 pb-10 pt-2 sm:px-5">
      <InterviewPageHeader
        title="AI 动态追问面试"
        subtitle="按考点逐层深挖，根据你的回答实时追问"
        icon={<Sparkles className="size-6 text-white" aria-hidden />}
      />

      <main
        aria-busy={busy}
        className="mx-auto flex h-[min(52rem,calc(100dvh-10rem))] min-h-[28rem] w-full max-w-4xl min-w-0 flex-col [overflow-wrap:anywhere]"
      >
        {/* 进度条卡片（对齐普通模拟面试） */}
        <section className="mb-4 rounded-2xl border border-slate-100 bg-white p-4 shadow-sm dark:border-slate-700 dark:bg-slate-800 dark:shadow-slate-900/50 sm:p-6">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
              <span className="shrink-0 text-sm font-semibold text-slate-700 dark:text-slate-300">
                考点 {currentTopicNumber} / {topicCount}
              </span>
              {detail?.focus && (
                <span className="min-w-0 break-words text-sm font-medium text-slate-900 dark:text-white">
                  · {detail.focus}
                </span>
              )}
              {detail?.status !== 'COMPLETED' && (
                <span className={`shrink-0 rounded-full px-2.5 py-0.5 text-xs font-medium ${KIND_BADGE_CLASSES[currentKind]}`}>
                  {KIND_LABELS[currentKind]}
                </span>
              )}
            </div>
            <div className="flex shrink-0 items-center gap-3">
              <span className="text-sm text-slate-500 dark:text-slate-400">{progress}%</span>
              <button
                type="button"
                onClick={onBack}
                className="rounded-lg px-2.5 py-1.5 text-sm text-slate-600 transition-colors hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-700"
              >
                离开
              </button>
            </div>
          </div>
          <div className="h-2 overflow-hidden rounded-full bg-slate-200 dark:bg-slate-700">
            <div
              className="h-full rounded-full bg-gradient-to-r from-primary-500 to-primary-600 transition-all duration-300"
              style={{ width: `${progress}%` }}
            />
          </div>
        </section>

        {/* 对话与输入面板（对齐普通模拟面试） */}
        <section className="flex min-h-0 flex-1 flex-col overflow-hidden rounded-2xl border border-slate-100 bg-white shadow-sm dark:border-slate-700 dark:bg-slate-800 dark:shadow-slate-900/50">
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-5 sm:px-6">
            {error && (
              <div
                role="alert"
                className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-red-200 bg-red-50 px-4 py-2.5 text-sm text-red-700 dark:border-red-900/60 dark:bg-red-950/40 dark:text-red-200"
              >
                <span>{error}</span>
                <button
                  type="button"
                  onClick={() => setError('')}
                  className="rounded-lg px-2 py-1 text-xs font-medium underline-offset-2 hover:underline"
                >
                  关闭
                </button>
              </div>
            )}

            {!ready && detail && detail.status !== 'COMPLETED' && (
              <div className="flex flex-wrap items-center gap-2 rounded-xl bg-slate-50 px-4 py-2.5 text-sm text-slate-600 dark:bg-slate-700/50 dark:text-slate-300">
                <span>
                  {busy
                    ? '正在恢复面试状态…'
                    : hasPendingTurn
                      ? '本轮可能仍在服务端处理，可刷新状态后安全重试。'
                      : '面试尚未准备完成，请刷新状态重试。'}
                </span>
                {!busy && (
                  <button
                    type="button"
                    onClick={() => void loadInterview()}
                    className="font-medium text-primary-600 underline underline-offset-2 dark:text-primary-400"
                  >
                    刷新并重试
                  </button>
                )}
              </div>
            )}

            {/* 已完成的历史问答轮次：问题 → 回答 → 默认收起的实时评价 */}
            {history.map((turn, index) => {
              const turnKind = turn.kind ?? 'main';
              return (
                <div key={`${index}-${turn.question}`} className="space-y-3">
                  <InterviewMessageBubble
                    role="interviewer"
                    text={turn.question}
                    category={`${turn.topic} · ${KIND_LABELS[turnKind]}`}
                  />
                  <InterviewMessageBubble role="user" text={turn.answer} />
                  <AdaptiveTurnReviewToggle
                    review={{
                      score: turn.score,
                      feedback: turn.feedback,
                      strengths: turn.strengths,
                      gaps: turn.gaps,
                    }}
                  />
                </div>
              );
            })}

            {/* 当前提交中的轮次：保证问题始终在回答之上，避免气泡倒置 */}
            {inFlightTurn ? (
              <div className="space-y-3">
                <InterviewMessageBubble
                  role="interviewer"
                  text={inFlightTurn.question}
                  category={`${inFlightTurn.topic} · ${KIND_LABELS[inFlightTurn.kind]}`}
                />
                <InterviewMessageBubble role="user" text={inFlightTurn.answer} />
                {liveFeedback && <AdaptiveTurnReviewToggle review={liveFeedback} />}
                {streamText && (
                  <InterviewMessageBubble
                    role="interviewer"
                    text={streamText}
                    category="面试官正在提问"
                    suffix={<span className="ml-1 inline-block animate-pulse">▍</span>}
                  />
                )}
                {!streamText && nextQuestionArrived && detail && (
                  <InterviewMessageBubble
                    role="interviewer"
                    text={detail.question}
                    category={`${detail.focus} · ${KIND_LABELS[currentKind]}`}
                  />
                )}
              </div>
            ) : (
              <>
                {streamText && (
                  <InterviewMessageBubble
                    role="interviewer"
                    text={streamText}
                    category="面试官正在提问"
                    suffix={<span className="ml-1 inline-block animate-pulse">▍</span>}
                  />
                )}
                {!streamText && detail?.question && detail.status !== 'COMPLETED' && (
                  <InterviewMessageBubble
                    role="interviewer"
                    text={detail.question}
                    category={`${detail.focus} · ${KIND_LABELS[currentKind]}`}
                  />
                )}
              </>
            )}

            {busy && !streamText && (
              <div role="status" className="flex items-center gap-2 pl-2 text-sm text-slate-500 dark:text-slate-400 sm:pl-11">
                <LoaderCircle className="size-4 shrink-0 animate-spin text-primary-500" aria-hidden />
                <span>{inFlightTurn ? '面试官正在评估你的回答并准备下一题…' : '正在处理面试请求…'}</span>
              </div>
            )}

            <div ref={bottomRef} />
          </div>

          {/* 底部输入栏 / 完成卡片 */}
          {detail?.status === 'COMPLETED' ? (
            <div className="border-t border-slate-200 bg-slate-50 p-4 dark:border-slate-700 dark:bg-slate-700/40 sm:p-5">
              <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <h2 className="text-base font-semibold text-slate-900 dark:text-white">面试报告已生成</h2>
                    {detail.report && (
                      <span className="rounded-full bg-primary-100 px-2.5 py-0.5 text-xs font-semibold text-primary-800 dark:bg-primary-900/40 dark:text-primary-200">
                        综合评分：{detail.report.overallScore}/100
                      </span>
                    )}
                  </div>
                  {detail.report?.overallFeedback && (
                    <p className="line-clamp-2 text-sm text-slate-600 dark:text-slate-300">
                      {detail.report.overallFeedback}
                    </p>
                  )}
                </div>
                <button
                  type="button"
                  onClick={onInterviewComplete}
                  className="shrink-0 rounded-xl bg-primary-600 px-5 py-2.5 text-sm font-medium text-white transition-colors hover:bg-primary-700"
                >
                  查看完整报告
                </button>
              </div>
            </div>
          ) : (
            <div className="border-t border-slate-200 bg-slate-50 p-3 dark:border-slate-600 dark:bg-slate-700/50 sm:p-4">
              <div className="flex flex-col gap-3 sm:flex-row">
                <textarea
                  value={answer}
                  onChange={event => setAnswer(event.target.value)}
                  onKeyDown={event => {
                    if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) {
                      event.preventDefault();
                      void submit();
                    }
                  }}
                  rows={3}
                  disabled={busy || !ready || hasPendingTurn}
                  placeholder="输入你的回答... (Ctrl/Cmd + Enter 提交)"
                  className="min-w-0 flex-1 resize-none rounded-xl border border-slate-300 bg-white px-4 py-3 text-sm text-slate-900 placeholder-slate-400 focus:border-transparent focus:outline-none focus:ring-2 focus:ring-primary-500 disabled:opacity-60 dark:border-slate-500 dark:bg-slate-800 dark:text-white dark:placeholder-slate-500"
                />
                <div className="flex flex-row gap-2 sm:flex-col">
                  <button
                    type="button"
                    disabled={busy || !ready || (!hasPendingTurn && !answer.trim())}
                    onClick={() => void submit()}
                    className="inline-flex flex-1 items-center justify-center gap-2 rounded-xl bg-primary-500 px-6 py-3 text-sm font-medium text-white transition-colors hover:bg-primary-600 disabled:cursor-not-allowed disabled:opacity-50 sm:flex-none"
                  >
                    {busy ? (
                      <>
                        <LoaderCircle className="size-4 animate-spin" aria-hidden />
                        提交中
                      </>
                    ) : (
                      <>
                        <Send className="size-4" aria-hidden />
                        {hasPendingTurn ? '重试本轮' : '提交'}
                      </>
                    )}
                  </button>
                  <button
                    type="button"
                    disabled={busy || !ready || hasPendingTurn}
                    onClick={() => setConfirmFinish(true)}
                    className="rounded-xl bg-slate-200 px-6 py-3 text-sm font-medium text-slate-700 transition-colors hover:bg-slate-300 disabled:cursor-not-allowed disabled:opacity-50 dark:bg-slate-600 dark:text-slate-200 dark:hover:bg-slate-500"
                  >
                    提前交卷
                  </button>
                </div>
              </div>
            </div>
          )}
        </section>
      </main>

      <ConfirmDialog
        open={confirmFinish}
        title="提前交卷"
        message="确定要提前交卷并生成当前面试报告吗？"
        confirmText="确定交卷"
        cancelText="取消"
        confirmVariant="warning"
        loading={busy}
        onConfirm={() => {
          setConfirmFinish(false);
          void submit(true);
        }}
        onCancel={() => setConfirmFinish(false)}
      />
    </div>
  );
}
