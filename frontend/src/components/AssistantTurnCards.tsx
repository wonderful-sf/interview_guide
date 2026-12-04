import { useState } from 'react';
import { ArrowRight, BookOpen, Briefcase, ClipboardCheck, MessageSquare, Users } from 'lucide-react';
import { Link } from 'react-router-dom';
import type { AssistantCard, AssistantDecision, AssistantDifficulty, AssistantInterrupt } from '../api/assistant';

const difficultyLabels = { junior: '初级', mid: '中级', senior: '高级' };
const icons = {
  JOB_RECOMMENDATION: Briefcase,
  MOCK_INTERVIEW: ClipboardCheck,
  KNOWLEDGE_SOURCES: BookOpen,
  CANDIDATE_RECOMMENDATION: Users,
  CONVERSATION: MessageSquare,
};
const cardStyle = 'min-w-0 space-y-3 rounded-xl border border-slate-200 bg-white p-3 [overflow-wrap:anywhere] dark:border-slate-700 dark:bg-slate-900 sm:p-4';
const actionStyle = 'inline-flex min-h-10 items-center justify-center gap-2 rounded-lg px-3 py-2 text-sm font-medium disabled:opacity-50';
const primary = `${actionStyle} bg-primary-600 text-white hover:bg-primary-700`;
const secondary = `${actionStyle} border border-slate-200 hover:bg-slate-100 dark:border-slate-700 dark:hover:bg-slate-800`;
const linkStyle = `${actionStyle} bg-primary-50 text-primary-700 hover:bg-primary-100 dark:bg-slate-800 dark:text-primary-200`;
const fieldStyle = 'w-full min-w-0 rounded-lg border border-slate-200 bg-white px-2 py-2 text-sm dark:border-slate-700 dark:bg-slate-900';
const tagStyle = 'max-w-full rounded-full bg-slate-100 px-2 py-1 text-xs [overflow-wrap:anywhere] dark:bg-slate-800';
const communicatedBadge = 'inline-flex shrink-0 items-center rounded-full bg-emerald-50 px-2 py-0.5 text-xs font-medium text-emerald-700 dark:bg-emerald-950 dark:text-emerald-300';

export default function AssistantTurnCards({ cards }: { cards: AssistantCard[] }) {
  if (!cards.length) return null;
  return <div className="mt-3 grid gap-2">
    {cards.map(card => {
      const Icon = icons[card.type];
      const conversationId = card.type === 'JOB_RECOMMENDATION' ? card.meta.conversationId
        : card.type === 'CANDIDATE_RECOMMENDATION' ? card.meta.existingConversationId : null;
      const communicated = card.type === 'JOB_RECOMMENDATION' || card.type === 'CANDIDATE_RECOMMENDATION'
        ? Boolean(card.meta.communicated) : false;
      return <article key={`${card.type}:${card.url}`} className={cardStyle}>
        <div className="flex items-start gap-2">
          <Icon aria-hidden className="mt-0.5 size-4 shrink-0 text-primary-600" />
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="font-semibold">{card.title}</h3>
              {communicated && <span className={communicatedBadge}>已沟通</span>}
            </div>
            {card.subtitle && <p className="text-xs text-slate-600 dark:text-slate-400">{card.subtitle}</p>}
          </div>
        </div>
        <p>{card.summary}</p>
        {card.type === 'JOB_RECOMMENDATION' && card.meta.missingSkills.length > 0 && (
          <div aria-label="待补技能" className="flex flex-wrap gap-1">
            {card.meta.missingSkills.map(skill => <span key={skill} className={tagStyle}>{skill}</span>)}
          </div>
        )}
        {card.type === 'MOCK_INTERVIEW' && (
          <p className="text-xs text-slate-600 dark:text-slate-400">
            {card.meta.skillName} · {difficultyLabels[card.meta.difficulty]} · {card.meta.totalQuestions} 题 · {card.meta.resumeLabel || '无简历'}
          </p>
        )}
        {card.type === 'KNOWLEDGE_SOURCES' && (
          <ul className="list-inside list-disc space-y-1">
            {[...new Set(card.meta.sources.map(source => source.name))].map(name => <li key={name}>{name}</li>)}
          </ul>
        )}
        {card.type === 'CANDIDATE_RECOMMENDATION' && (
          <>
            {card.meta.matchedSkills.length > 0 && (
              <div aria-label="匹配技能" className="flex flex-wrap gap-1">
                {card.meta.matchedSkills.map(skill => <span key={skill} className={tagStyle}>{skill}</span>)}
              </div>
            )}
            {card.meta.verifyQuestions.length > 0 && (
              <div>
                <p className="text-xs font-medium text-slate-600 dark:text-slate-400">待核实问题</p>
                <ul className="mt-1 list-inside list-disc space-y-1 text-sm">
                  {card.meta.verifyQuestions.map(question => <li key={question}>{question}</li>)}
                </ul>
              </div>
            )}
          </>
        )}
        <div className="flex flex-wrap items-center gap-2">
          <Link to={card.url} className={card.type === 'MOCK_INTERVIEW' || card.type === 'CONVERSATION' ? primary : linkStyle}>
            {card.actionLabel}<ArrowRight aria-hidden className="size-4 shrink-0" />
          </Link>
          {conversationId != null && (
            <Link to={`/messages/${conversationId}`} className={secondary}>
              <MessageSquare aria-hidden className="size-4 shrink-0" />继续沟通
            </Link>
          )}
        </div>
      </article>;
    })}
  </div>;
}

export function PendingInterruptCard({ pending, busy, onDecision }: {
  pending: AssistantInterrupt;
  busy: boolean;
  onDecision: (decision: AssistantDecision) => void;
}) {
  return pending.actionType === 'START_CONVERSATION'
    ? <ConversationInterruptCard pending={pending} busy={busy} onDecision={onDecision} />
    : <InterviewInterruptCard pending={pending} busy={busy} onDecision={onDecision} />;
}

function InterviewInterruptCard({ pending, busy, onDecision }: {
  pending: Extract<AssistantInterrupt, { actionType: 'MOCK_INTERVIEW' }>;
  busy: boolean;
  onDecision: (decision: AssistantDecision) => void;
}) {
  const [difficulty, setDifficulty] = useState(pending.payload.difficulty);
  const [questionCount, setQuestionCount] = useState(pending.payload.questionCount);
  const counts = [...new Set([6, 8, 10, 12, pending.payload.questionCount])].sort((a, b) => a - b);
  return <form aria-label="待确认的模拟面试" className={cardStyle} onSubmit={event => {
    event.preventDefault();
    if (!busy) onDecision({ decision: 'confirm', difficulty, questionCount });
  }}>
    <h3 className="flex items-start gap-2 font-semibold"><ClipboardCheck aria-hidden className="mt-0.5 size-4 shrink-0 text-primary-600" />{pending.title}</h3>
    <p className="text-sm text-slate-600 dark:text-slate-300">{pending.summary}</p>
    <fieldset disabled={busy} className="grid min-w-0 grid-cols-2 gap-3">
      <label className="min-w-0 space-y-1 text-sm"><span>难度</span>
        <select className={fieldStyle} value={difficulty} onChange={event => setDifficulty(event.target.value as AssistantDifficulty)}>
          {(Object.keys(difficultyLabels) as AssistantDifficulty[]).map(key => <option key={key} value={key}>{difficultyLabels[key]}</option>)}
        </select>
      </label>
      <label className="min-w-0 space-y-1 text-sm"><span>题数</span>
        <select className={fieldStyle} value={questionCount} onChange={event => setQuestionCount(Number(event.target.value))}>
          {counts.map(count => <option key={count} value={count}>{count} 题</option>)}
        </select>
      </label>
    </fieldset>
    <div className="flex flex-wrap gap-2">
      <button className={primary} type="submit" disabled={busy}>确认创建模拟面试</button>
      <button className={secondary} type="button" disabled={busy} onClick={() => onDecision({ decision: 'cancel' })}>取消</button>
    </div>
  </form>;
}

function ConversationInterruptCard({ pending, busy, onDecision }: {
  pending: Extract<AssistantInterrupt, { actionType: 'START_CONVERSATION' }>;
  busy: boolean;
  onDecision: (decision: AssistantDecision) => void;
}) {
  const [jobId, setJobId] = useState(pending.payload.jobId);
  const [greeting, setGreeting] = useState(pending.payload.greeting);
  const jobs = pending.payload.publishedJobs.length > 0
    ? pending.payload.publishedJobs : [{ id: pending.payload.jobId, title: pending.payload.jobTitle, city: '' }];
  const canConfirm = !busy && greeting.trim().length > 0 && greeting.trim().length <= 500;
  return <form aria-label="待确认的沟通" className={cardStyle} onSubmit={event => {
    event.preventDefault();
    if (canConfirm) onDecision({ decision: 'confirm', jobId, greeting: greeting.trim() });
  }}>
    <h3 className="flex items-start gap-2 font-semibold"><MessageSquare aria-hidden className="mt-0.5 size-4 shrink-0 text-primary-600" />{pending.title}</h3>
    <p className="text-sm text-slate-600 dark:text-slate-300">{pending.summary}</p>
    <fieldset disabled={busy} className="grid min-w-0 gap-3">
      <label className="min-w-0 space-y-1 text-sm"><span>沟通岗位</span>
        <select className={fieldStyle} value={jobId} onChange={event => setJobId(Number(event.target.value))}>
          {jobs.map(job => <option key={job.id} value={job.id}>{job.city ? `${job.title} · ${job.city}` : job.title}</option>)}
        </select>
      </label>
      <label className="min-w-0 space-y-1 text-sm"><span>招呼语</span>
        <textarea
          className={`${fieldStyle} min-h-24 resize-y`}
          value={greeting}
          maxLength={500}
          onChange={event => setGreeting(event.target.value)}
        />
      </label>
    </fieldset>
    <p className="text-xs text-slate-500 dark:text-slate-400">{greeting.trim().length}/500 字</p>
    <div className="flex flex-wrap gap-2">
      <button className={primary} type="submit" disabled={!canConfirm}>确认发起沟通</button>
      <button className={secondary} type="button" disabled={busy} onClick={() => onDecision({ decision: 'cancel' })}>取消</button>
    </div>
  </form>;
}
