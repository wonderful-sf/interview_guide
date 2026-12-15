// 面试相关类型定义

import type { CategoryDTO } from '../api/skill';

export interface InterviewSession {
  mode?: 'STATIC' | 'ADAPTIVE';
  sessionId: string;
  resumeText: string;
  totalQuestions: number;
  currentQuestionIndex: number;
  questions: InterviewQuestion[];
  status: 'CREATED' | 'IN_PROGRESS' | 'COMPLETED' | 'EVALUATED';
  knowledgeBaseId?: number | null;
  interviewCategory?: string | null;
}

export interface InterviewQuestion {
  questionIndex: number;
  question: string;
  type: string;
  category: string;
  topicSummary?: string | null;
  userAnswer: string | null;
  score: number | null;
  feedback: string | null;
  isFollowUp?: boolean;
  parentQuestionIndex?: number | null;
  referenceAnswer?: string | null;
  keyPoints?: string[];
  scoringRubric?: string | null;
  sourceContext?: string | null;
}

export interface CreateInterviewRequest {
  resumeText: string;
  questionCount: number;
  resumeId?: number;
  forceCreate?: boolean;
  skillId: string;
  difficulty?: string;
  customCategories?: CategoryDTO[];
  jdText?: string;
  requestId?: string;
}

export interface AdaptiveInterviewRequest {
  skillId: string;
  difficulty: string;
  resumeId?: number;
  resumeText?: string;
  jobDescription?: string;
  requestId?: string;
}

export interface AdaptiveDetail {
  sessionId: string;
  mode: 'ADAPTIVE';
  status: string;
  topics: string[];
  topicIndex: number;
  question: string;
  focus: string;
  questionKind: 'main' | 'hint' | 'followup';
  feedback?: { score: number; feedback: string; strengths: string[]; gaps: string[] } | null;
  history: { topic: string; question: string; answer: string; feedback: string; score: number; kind?: 'main' | 'hint' | 'followup'; strengths?: string[]; gaps?: string[] }[];
  report?: InterviewReport | null;
  pending?: { question?: string } | null;
  turn: number;
}

export interface AdaptiveStreamHandlers {
  onQuestion: (value: { sessionId: string; question: string; topic: string; kind: string; turn: number }) => void;
  onFeedback: (value: NonNullable<AdaptiveDetail['feedback']>) => void;
  onReport: (value: InterviewReport) => void;
  onDone?: (value: AdaptiveDetail) => void;
  onChunk?: (text: string) => void;
}

export interface SubmitAnswerRequest {
  sessionId: string;
  questionIndex: number;
  answer: string;
}

export interface SubmitAnswerResponse {
  hasNextQuestion: boolean;
  nextQuestion: InterviewQuestion | null;
  currentIndex: number;
  totalQuestions: number;
}

export interface CurrentQuestionResponse {
  completed: boolean;
  question?: InterviewQuestion;
  message?: string;
}

export interface InterviewReport {
  sessionId: string;
  totalQuestions: number;
  overallScore: number;
  categoryScores: CategoryScore[];
  questionDetails: QuestionEvaluation[];
  overallFeedback: string;
  strengths: string[];
  improvements: string[];
  referenceAnswers: ReferenceAnswer[];
}

export interface CategoryScore {
  category: string;
  score: number;
  questionCount: number;
}

export interface QuestionEvaluation {
  questionIndex: number;
  question: string;
  category: string;
  userAnswer: string;
  score: number;
  feedback: string;
}

export interface ReferenceAnswer {
  questionIndex: number;
  question: string;
  referenceAnswer: string;
  keyPoints: string[];
}
