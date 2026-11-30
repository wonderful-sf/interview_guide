import { request } from './request';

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
}

export interface AssistantDetail {
  session: AssistantSession;
  turns: AssistantTurn[];
}

interface AssistantReply {
  session: AssistantSession;
  turn: AssistantTurn;
}

const sessions = '/api/assistant/sessions';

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
};
