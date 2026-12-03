import { request } from './request';
import { streamSse } from './stream';

export interface AssistantSession {
  id: number;
  title: string;
  turnCount: number;
  updatedAt: string;
}

export interface AssistantTurn {
  turnNumber: number;
  question: string;
  answer: string;
  intent?: 'GENERAL_CHAT' | 'JOB_SEARCH' | 'MOCK_INTERVIEW' | 'KNOWLEDGE_QA';
  cards?: AssistantCard[];
}

export interface AssistantDetail {
  session: AssistantSession;
  turns: AssistantTurn[];
  pendingInterrupt?: AssistantInterrupt | null;
}

export type AssistantDifficulty = 'junior' | 'mid' | 'senior';

type CardDetails =
  | { type: 'JOB_RECOMMENDATION'; meta: { jobId: number; missingSkills: string[] } }
  | { type: 'MOCK_INTERVIEW'; meta: { skillName: string; difficulty: AssistantDifficulty; totalQuestions: number; resumeLabel?: string | null; resumeSource?: string } }
  | { type: 'KNOWLEDGE_SOURCES'; meta: { sources: { ref: string; name: string; filename?: string | null }[] } };

export type AssistantCard = CardDetails & {
  title: string;
  subtitle?: string | null;
  summary: string;
  url: string;
  actionLabel: string;
};

export interface AssistantInterrupt {
  actionType: 'MOCK_INTERVIEW';
  title: string;
  summary: string;
  question: string;
  expectedTurnCount: number;
  payload: { difficulty: AssistantDifficulty; questionCount: number };
}

export type AssistantDecision =
  | { decision: 'cancel' }
  | { decision: 'confirm'; difficulty: AssistantDifficulty; questionCount: number };

export interface AssistantReply {
  session: AssistantSession;
  turn: AssistantTurn;
}

const sessions = '/api/assistant/sessions';

interface StreamCallbacks {
  stage: (event: { stage: string; message?: string }) => void;
  chunk: (text: string) => void;
  interrupt: (pending: AssistantInterrupt) => void;
  done: (reply: AssistantReply) => void;
}

async function assistantStream(url: string, body: object, callbacks: StreamCallbacks, signal?: AbortSignal) {
  let terminal = false;
  let failure: Error | undefined;
  await streamSse({
    url,
    init: { method: 'POST', credentials: 'include', signal, body: JSON.stringify(body),
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' } },
    trimDataPrefixSpace: true,
    onMessage: () => undefined,
    onEvent(name, data) {
      switch (name) {
        case 'stage': callbacks.stage(JSON.parse(data)); break;
        case 'chunk': callbacks.chunk(JSON.parse(data).text); break;
        case 'interrupt': callbacks.interrupt(JSON.parse(data)); terminal = true; break;
        case 'done': callbacks.done(JSON.parse(data)); terminal = true; break;
        case 'error': throw new Error(JSON.parse(data).message || '助手请求失败');
      }
    },
    onComplete: () => { if (!terminal) failure = new Error('助手回复提前结束，请重试'); },
    onError: error => { failure = error; },
  });
  if (failure) throw failure;
}

export const assistantApi = {
  list: (signal?: AbortSignal) => request.get<AssistantSession[]>(sessions, { signal }),
  create: () => request.post<AssistantSession>(sessions),
  detail: (id: number, signal?: AbortSignal) => request.get<AssistantDetail>(`${sessions}/${id}`, { signal }),
  rename: (id: number, title: string) => request.put<AssistantSession>(`${sessions}/${id}/title`, { title }),
  remove: (id: number) => request.delete<void>(`${sessions}/${id}`),
  send: (id: number, question: string, expectedTurnCount: number) =>
    request.post<AssistantReply>(
      `${sessions}/${id}/messages`,
      { question, expectedTurnCount },
      { timeout: 200_000 },
    ),
  sendStream: (id: number, question: string, expectedTurnCount: number, callbacks: StreamCallbacks, signal?: AbortSignal) =>
    assistantStream(`${sessions}/${id}/messages/stream`, { question, expectedTurnCount }, callbacks, signal),
  confirmStream: (id: number, decision: AssistantDecision, callbacks: StreamCallbacks, signal?: AbortSignal) =>
    assistantStream(`${sessions}/${id}/confirm/stream`, decision, callbacks, signal),
};
