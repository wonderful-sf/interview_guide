const messagesPath = '/messages';
const jobPlazaPath = '/jobs';

export const ROUTES = {
  interview: '/interview',
  interviewCreate: (requestId: string) => `/interview/create/${requestId}`,
  interviewSession: (sessionId: string) => `/interview/session/${sessionId}`,
  interviewDetail: (sessionId: string) => `/interviews/${sessionId}`,
  resumeUpload: '/upload',
  resumeHistory: '/history',
  jobPlaza: jobPlazaPath,
  jobDetail: (jobId: number) => `${jobPlazaPath}/${jobId}`,
  hrJobs: '/hr',
  hrResumePlaza: '/hr/resumes',
  recruitingAssistant: '/recruiting-assistant',
  jobAssistant: '/job-assistant',
  messages: messagesPath,
  messageConversation: (conversationId: number) => `${messagesPath}/${conversationId}`,
  profile: '/profile',
  adminModels: '/admin/models',
  knowledgebase: '/knowledgebase',
  knowledgebaseChat: '/knowledgebase/chat',
  knowledgebaseUpload: '/knowledgebase/upload',
  knowledgebaseInterview: '/knowledgebase-interview',
} as const;

export const ROUTE_PATTERNS = {
  jobDetail: `${jobPlazaPath}/:jobId`,
  messageConversation: `${messagesPath}/:conversationId`,
  interviewCreate: 'interview/create/:requestId',
  interviewSession: 'interview/session/:activeSessionId',
  interviewDetail: 'interviews/:sessionId',
} as const;
