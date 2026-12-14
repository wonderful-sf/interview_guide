import { request, ResultError } from './request';
import { streamSse } from './stream';
import type {
  CreateInterviewRequest,
  CurrentQuestionResponse,
  InterviewReport,
  InterviewSession,
  SubmitAnswerRequest,
  SubmitAnswerResponse,
  AdaptiveInterviewRequest, AdaptiveDetail, AdaptiveStreamHandlers
} from '../types/interview';

const INTERVIEW_SESSION_NOT_FOUND = 3001;

function adaptiveStream(url: string, body: unknown, handlers: AdaptiveStreamHandlers): Promise<void> {
  return new Promise((resolve, reject) => {
    let failed: Error | null = null;
    let confirmed = false;
    void streamSse({
      url,
      init: { method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream' }, body: JSON.stringify(body) },
      onMessage: () => undefined,
      onEvent: (name, text) => {
        let value: Record<string, unknown>;
        try { value = JSON.parse(text) as Record<string, unknown>; }
        catch { failed = new Error('动态面试返回格式无效'); return; }
        if (name === 'question') handlers.onQuestion(value as unknown as Parameters<typeof handlers.onQuestion>[0]);
        else if (name === 'feedback') handlers.onFeedback(value as unknown as NonNullable<AdaptiveDetail['feedback']>);
        else if (name === 'report') handlers.onReport(value as unknown as InterviewReport);
        else if (name === 'done') { confirmed = true; handlers.onDone?.(value as unknown as AdaptiveDetail); }
        else if (name === 'chunk') handlers.onChunk?.(typeof value.text === 'string' ? value.text : '');
        else if (name === 'error') failed = new Error(typeof value.message === 'string' ? value.message : '动态面试失败');
      },
      onComplete: () => failed ? reject(failed) : confirmed ? resolve() : reject(new Error('面试连接中断，请重试原回答')),
      onError: reject,
    });
  });
}

export interface TextSessionMeta {
  sessionId: string;
  skillId: string;
  difficulty: string;
  resumeId: number | null;
  totalQuestions: number;
  status: string;
  evaluateStatus: string | null;
  evaluateError: string | null;
  overallScore: number | null;
  sourceType: string | null;
  knowledgeBaseId: number | null;
  interviewCategory?: string | null;
  createdAt: string;
  completedAt: string | null;
}

export const interviewApi = {
  async adaptiveDetail(sessionId: string): Promise<AdaptiveDetail> {
    return request.get<AdaptiveDetail>('/api/interview/sessions/' + sessionId + '/adaptive');
  },

  streamAdaptiveCreate(input: AdaptiveInterviewRequest, handlers: AdaptiveStreamHandlers): Promise<void> {
    return adaptiveStream('/api/interview/sessions/adaptive', input, handlers);
  },

  streamAdaptiveTurn(sessionId: string, input: { expectedTurn: number; turnId: string; answer: string; finish?: boolean }, handlers: AdaptiveStreamHandlers): Promise<void> {
    const action = input.finish ? 'finish' : 'turns';
    return adaptiveStream('/api/interview/sessions/' + sessionId + '/adaptive/' + action, input, handlers);
  },
  /**
   * 列出所有文字面试会话
   */
  async listSessions(): Promise<TextSessionMeta[]> {
    return request.get<TextSessionMeta[]>('/api/interview/sessions');
  },

  /**
   * 创建面试会话
   */
  async createSession(req: CreateInterviewRequest): Promise<InterviewSession> {
    return request.post<InterviewSession>('/api/interview/sessions', req, {
      timeout: 180000, // 3分钟超时，AI生成问题需要时间
    });
  },

  /**
   * 获取会话信息
   */
  async getSession(sessionId: string): Promise<InterviewSession> {
    return request.get<InterviewSession>(`/api/interview/sessions/${sessionId}`);
  },

  /**
   * 获取当前问题
   */
  async getCurrentQuestion(sessionId: string): Promise<CurrentQuestionResponse> {
    return request.get<CurrentQuestionResponse>(`/api/interview/sessions/${sessionId}/question`);
  },

  /**
   * 提交答案
   */
  async submitAnswer(req: SubmitAnswerRequest): Promise<SubmitAnswerResponse> {
    return request.post<SubmitAnswerResponse>(
      `/api/interview/sessions/${req.sessionId}/answers`,
      { questionIndex: req.questionIndex, answer: req.answer }
    );
  },

  /**
   * 获取面试报告
   */
  async getReport(sessionId: string): Promise<InterviewReport> {
    return request.get<InterviewReport>(`/api/interview/sessions/${sessionId}/report`);
  },

  /**
   * 查找未完成的面试会话
   */
  async findUnfinishedSession(resumeId: number): Promise<InterviewSession | null> {
    try {
      return await request.get<InterviewSession>(`/api/interview/sessions/unfinished/${resumeId}`);
    } catch (error) {
      if (error instanceof ResultError && error.httpStatus === 200 && error.code === INTERVIEW_SESSION_NOT_FOUND) {
        return null;
      }
      throw error;
    }
  },

  /**
   * 暂存答案（不进入下一题）
   */
  async saveAnswer(req: SubmitAnswerRequest): Promise<void> {
    return request.put<void>(
      `/api/interview/sessions/${req.sessionId}/answers`,
      { questionIndex: req.questionIndex, answer: req.answer }
    );
  },

  /**
   * 提前交卷
   */
  async completeInterview(sessionId: string): Promise<void> {
    return request.post<void>(`/api/interview/sessions/${sessionId}/complete`);
  },
};
