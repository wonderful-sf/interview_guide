import { BrowserRouter, Navigate, Outlet, Route, Routes, useLocation, useNavigate, useOutletContext, useParams } from 'react-router-dom';
import Layout from './components/Layout';
import AuthPage from './pages/AuthPage';
import { AuthProvider, ROLE_HOME, useAuth } from './auth/AuthContext';
import type { Role } from './api/auth';
import { useEffect, useState, Suspense, lazy } from 'react';
import { historyApi, type InterviewDetail } from './api/history';
import { interviewApi } from './api/interview';
import type { Difficulty } from './hooks/useInterviewConfig';
import type { CategoryDTO } from './api/skill';
import { Loader2 } from 'lucide-react';
import { ROUTE_PATTERNS, ROUTES } from './constants/routes';

// Lazy load components
const BatchUploadPage = lazy(() => import('./pages/BatchUploadPage'));
const HistoryList = lazy(() => import('./pages/HistoryPage'));
const ResumeDetailPage = lazy(() => import('./pages/ResumeDetailPage'));
const Interview = lazy(() => import('./pages/InterviewPage'));
const AdaptiveInterviewPage = lazy(() => import('./pages/AdaptiveInterviewPage'));
const InterviewHistoryPage = lazy(() => import('./pages/InterviewHistoryPage'));
const KnowledgeBaseQueryPage = lazy(() => import('./pages/KnowledgeBaseQueryPage'));
const KnowledgeBaseManagePage = lazy(() => import('./pages/KnowledgeBaseManagePage'));
const KnowledgeBaseInterviewPage = lazy(() => import('./pages/KnowledgeBaseInterviewLandingPage'));
const KnowledgeBaseInterviewQuestionsPage = lazy(() => import('./pages/KnowledgeBaseInterviewQuestionsPage'));
const AssistantChatPage = lazy(() => import('./pages/AssistantChatPage'));
const KnowledgeBaseInterviewSessionPage = lazy(() => import('./pages/KnowledgeBaseInterviewSessionPage'));
const InterviewSchedulePage = lazy(() => import('./pages/InterviewSchedulePage'));
const InterviewHubPage = lazy(() => import('./pages/InterviewHubPage'));
const JobPlazaPage = lazy(() => import('./pages/JobPlazaPage'));
const HrResumePlazaPage = lazy(() => import('./pages/HrResumePlazaPage'));
const MessagesPage = lazy(() => import('./pages/MessagesPage'));
const JobDetailPage = lazy(() => import('./pages/JobDetailPage'));
const HrJobsPage = lazy(() => import('./pages/HrJobsPage'));
const AdminAccountsPage = lazy(() => import('./pages/AdminAccountsPage'));
const ProfilePage = lazy(() => import('./pages/ProfilePage'));
const SettingsPage = lazy(() => import('./pages/SettingsPage'));
const InterviewDetailPanel = lazy(() => import('./components/InterviewDetailPanel'));

// Loading component
const Loading = () => (
  <div className="flex items-center justify-center min-h-[50vh]">
    <div className="w-10 h-10 border-3 border-slate-200 border-t-primary-500 rounded-full animate-spin" />
  </div>
);

// 历史记录列表包装器
function HistoryListWrapper() {
  const navigate = useNavigate();

  const handleSelectResume = (id: number) => {
    navigate(`/history/${id}`);
  };

  return <HistoryList onSelectResume={handleSelectResume} />;
}

// 简历详情包装器
function ResumeDetailWrapper() {
  const { resumeId } = useParams<{ resumeId: string }>();
  const navigate = useNavigate();
  const { openInterviewModalWithResume } = useOutletContext<{ openInterviewModalWithResume: (resumeId: number) => void }>();

  if (!resumeId) {
    return <Navigate to="/history" replace />;
  }

  const handleBack = () => {
    navigate('/history');
  };

  const handleStartInterview = (id: number) => {
    openInterviewModalWithResume(id);
  };

  return (
    <ResumeDetailPage
      resumeId={parseInt(resumeId, 10)}
      onBack={handleBack}
      onStartInterview={handleStartInterview}
    />
  );
}

interface InterviewEntryState {
  resumeId?: number;
  resumeText?: string;
  sessionIdToResume?: string;
  interviewConfig?: {
    skillId?: string;
    difficulty?: Difficulty;
    questionCount?: number;
    mode?: 'STATIC' | 'ADAPTIVE';
    customCategories?: CategoryDTO[];
    jdText?: string;
  };
}

// 模拟面试包装器
function InterviewWrapper() {
  const { requestId, activeSessionId } = useParams<{
    requestId: string;
    activeSessionId: string;
  }>();
  const navigate = useNavigate();
  const location = useLocation();
  const { session } = useAuth();
  const entryState = (location.state as InterviewEntryState | undefined) ?? {};
  const [resumeText, setResumeText] = useState<string>('');
  const [loading, setLoading] = useState(true);
  const effectiveResumeId = entryState.resumeId;
  const resumeSessionId = activeSessionId ?? entryState.sessionIdToResume;
  const [resolvedMode, setResolvedMode] = useState<'STATIC' | 'ADAPTIVE' | null>(entryState.interviewConfig?.mode ?? null);
  const [modeError, setModeError] = useState('');

  useEffect(() => {
    if (!resumeSessionId || entryState.interviewConfig?.mode) return;
    let cancelled = false;
    setResolvedMode(null);
    void interviewApi.getSession(resumeSessionId).then(value => {
      if (!cancelled) setResolvedMode(value.mode ?? 'STATIC');
    }).catch(() => { if (!cancelled) setModeError('加载面试失败，请刷新重试'); });
    return () => { cancelled = true; };
  }, [resumeSessionId, entryState.interviewConfig?.mode]);

  useEffect(() => {
    // 优先从location state获取resumeText
    const stateText = entryState.resumeText;
    if (stateText) {
      setResumeText(stateText);
      setLoading(false);
    } else if (effectiveResumeId) {
      // 如果没有，从API获取简历详情
      historyApi.getResumeDetail(effectiveResumeId)
        .then(resume => {
          setResumeText(resume.resumeText);
          setLoading(false);
        })
        .catch(err => {
          console.error('获取简历文本失败', err);
          setLoading(false);
        });
    } else {
      setLoading(false);
    }
  }, [effectiveResumeId, entryState.resumeText]);

  const handleBack = () => {
    if (effectiveResumeId) {
      navigate(`/history/${effectiveResumeId}`, { replace: false });
      return;
    }
    navigate('/history', { replace: false });
  };

  const handleInterviewComplete = () => {
    const sessionId = activeSessionId ?? entryState.sessionIdToResume;
    if (session?.sharedWorkspaceEnabled === false && sessionId) {
      navigate(ROUTES.interviewDetail(sessionId));
      return;
    }
    navigate('/interviews');
  };

  const handleSessionCreated = (sessionId: string) => {
    navigate(ROUTES.interviewSession(sessionId), { replace: true, state: entryState });
  };

  if (!requestId && !activeSessionId && !entryState.sessionIdToResume) {
    return (
      <Navigate
        to={ROUTES.interviewCreate(crypto.randomUUID())}
        replace
        state={{ ...entryState, resumeId: effectiveResumeId }}
      />
    );
  }

  if (modeError) return <p role="alert" className="p-4 text-red-600">{modeError}</p>;
  if (loading || (resumeSessionId && !resolvedMode)) {
    return (
      <div className="flex items-center justify-center min-h-screen">
        <div className="text-center">
          <div className="w-10 h-10 border-3 border-slate-200 border-t-primary-500 rounded-full mx-auto mb-4 animate-spin" />
          <p className="text-slate-500">加载中...</p>
        </div>
      </div>
    );
  }

  if (resolvedMode === 'ADAPTIVE') {
    return <AdaptiveInterviewPage resumeText={resumeText} resumeId={effectiveResumeId}
      sessionIdToResume={activeSessionId ?? entryState.sessionIdToResume} requestId={requestId}
      initialConfig={entryState.interviewConfig} onBack={handleBack} onSessionCreated={handleSessionCreated}
      onInterviewComplete={handleInterviewComplete} />;
  }

  return (
    <Interview
      resumeText={resumeText}
      resumeId={effectiveResumeId}
      sessionIdToResume={activeSessionId ?? entryState.sessionIdToResume}
      requestId={requestId}
      initialConfig={entryState.interviewConfig}
      onBack={handleBack}
      onSessionCreated={handleSessionCreated}
      onInterviewComplete={handleInterviewComplete}
    />
  );
}

function RequireRole({ role }: { role: Role }) {
  const { session, loading } = useAuth();
  if (loading) return <Loading />;
  const account = session?.account;
  if (!account) return <Navigate to="/" replace />;
  if (account.role !== role) return <Navigate to={ROLE_HOME[account.role]} replace />;
  return <Outlet />;
}

function RequireSignedIn() {
  const { session, loading } = useAuth();
  if (loading) return <Loading />;
  if (!session?.account) return <Navigate to="/" replace />;
  return <Outlet />;
}

function RequireKnowledgeBaseRole() {
  const role = useAuth().session?.account?.role;
  return role === 'HR' ? <Navigate to={ROLE_HOME.HR} replace /> : <Outlet />;
}

function RequireCommunicationRole() {
  const { session, loading } = useAuth();
  if (loading) return <Loading />;
  const account = session?.account;
  if (!account) return <Navigate to="/" replace />;
  if (account.role !== 'HR' && account.role !== 'CANDIDATE') {
    return <Navigate to={ROLE_HOME[account.role]} replace />;
  }
  return <Outlet />;
}

function App() {
  return (
    <BrowserRouter>
      <AuthProvider>
        <Suspense fallback={<Loading />}>
          <Routes>
            <Route path="/" element={<AuthPage key="login" />} />
            <Route path="/register" element={<AuthPage key="register" registering />} />
            <Route element={<RequireSignedIn />}>
              <Route element={<Layout />}>
                <Route path={ROUTES.profile} element={<ProfilePage />} />
                <Route element={<RequireKnowledgeBaseRole />}>
                  <Route path={ROUTES.knowledgebase} element={<KnowledgeBaseManagePageWrapper />} />
                  <Route path={ROUTES.knowledgebaseChat} element={<KnowledgeBaseQueryPageWrapper />} />
                  <Route path={ROUTES.knowledgebaseInterview} element={<KnowledgeBaseInterviewPage />} />
                  <Route path="knowledgebase-interview/:knowledgeBaseId/questions" element={<KnowledgeBaseInterviewQuestionsPage />} />
                </Route>
              </Route>
            </Route>
            <Route element={<RequireCommunicationRole />}>
              <Route element={<Layout />}>
                <Route path={ROUTES.messages} element={<MessagesPage />} />
                <Route path={ROUTE_PATTERNS.messageConversation} element={<MessagesPage />} />
              </Route>
            </Route>
            <Route element={<RequireRole role="HR" />}>
              <Route element={<Layout />}>
                <Route path={ROUTES.hrJobs} element={<HrJobsPage />} />
                <Route path={ROUTES.hrResumePlaza} element={<HrResumePlazaPage />} />
                <Route path={ROUTES.recruitingAssistant} element={<AssistantChatPage key="HR" role="HR" />} />
              </Route>
            </Route>
            <Route element={<RequireRole role="ADMIN" />}>
              <Route element={<Layout />}>
                <Route path="admin" element={<AdminAccountsPage />} />
                <Route path={ROUTES.adminModels} element={<SettingsPage />} />
                <Route path="settings" element={<Navigate to={ROUTES.adminModels} replace />} />
                <Route path={ROUTES.knowledgebaseUpload} element={<BatchUploadPage key="knowledgeBase" kind="knowledgeBase" />} />
              </Route>
            </Route>
            <Route element={<RequireRole role="CANDIDATE" />}>
              <Route element={<Layout />}>

                {/* 上传页面 */}
                <Route path="upload" element={<BatchUploadPage key="resume" kind="resume" />} />

                {/* 历史记录列表（简历库） */}
                <Route path="history" element={<HistoryListWrapper />} />

                {/* 简历详情 */}
                <Route path="history/:resumeId" element={<ResumeDetailWrapper />} />

                {/* 面试中心 */}
                <Route path="interview-hub" element={<InterviewHubPage />} />

                {/* 招聘广场 */}
                <Route path={ROUTES.jobPlaza} element={<JobPlazaPage />} />
                <Route path={ROUTES.jobAssistant} element={<AssistantChatPage key="CANDIDATE" role="CANDIDATE" />} />
                <Route path={ROUTE_PATTERNS.jobDetail} element={<JobDetailPage />} />

                {/* 面试记录列表 */}
                <Route path="interviews" element={<InterviewHistoryWrapper />} />

                {/* 面试详情报告 */}
                <Route path={ROUTE_PATTERNS.interviewDetail} element={<InterviewDetailPageWrapper />} />

                {/* 模拟面试（通用入口） */}
                <Route path={ROUTES.interview.slice(1)} element={<InterviewWrapper />} />

                {/* 创建中的文本面试，请求 ID 用于刷新幂等 */}
                <Route path={ROUTE_PATTERNS.interviewCreate} element={<InterviewWrapper />} />

                {/* 进行中的文本面试，刷新时按会话 ID 恢复 */}
                <Route path={ROUTE_PATTERNS.interviewSession} element={<InterviewWrapper />} />

                {/* 知识库面试 */}
                <Route path="knowledgebase-interview/:knowledgeBaseId/interviews" element={<KnowledgeBaseInterviewHistoryWrapper />} />
                <Route path="knowledgebase-interview/:knowledgeBaseId/interviews/:sessionId" element={<InterviewDetailPageWrapper />} />
                <Route path="knowledgebase-interview/:sessionId" element={<KnowledgeBaseInterviewSessionPage />} />

                {/* 面试日程管理 */}
                <Route path="interview-schedule" element={<InterviewSchedulePage />} />
              </Route>
            </Route>
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </Suspense>
      </AuthProvider>
    </BrowserRouter>
  );
}

// 面试记录页面包装器
function InterviewHistoryWrapper() {
  const navigate = useNavigate();
  const { openInterviewModalWithResume } = useOutletContext<{ openInterviewModalWithResume: (resumeId: number) => void }>();

  const handleBack = () => {
    navigate('/history');
  };

  const handleViewInterview = async (sessionId: string, _resumeId?: number) => {
    navigate(`/interviews/${sessionId}`);
  };

  const handleRestartInterview = (resumeId: number) => {
    openInterviewModalWithResume(resumeId);
  };

  const handleContinueInterview = (sessionId: string) => {
    navigate(ROUTES.interviewSession(sessionId));
  };

  return <InterviewHistoryPage onBack={handleBack} onViewInterview={handleViewInterview} onRestartInterview={handleRestartInterview} onContinueInterview={handleContinueInterview} />;
}

// 知识库面试记录页面包装器
function KnowledgeBaseInterviewHistoryWrapper() {
  const navigate = useNavigate();
  const { knowledgeBaseId } = useParams<{ knowledgeBaseId: string }>();
  const id = knowledgeBaseId ? Number(knowledgeBaseId) : NaN;

  if (Number.isNaN(id)) {
    return <Navigate to="/knowledgebase-interview" replace />;
  }

  const handleBack = () => {
    navigate(`/knowledgebase-interview/${id}/questions`);
  };

  const handleViewInterview = (sessionId: string) => {
    navigate(`/knowledgebase-interview/${id}/interviews/${sessionId}`);
  };

  const handleContinueInterview = (sessionId: string) => {
    navigate(`/knowledgebase-interview/${sessionId}`, { state: { knowledgeBaseId: id } });
  };

  return (
    <InterviewHistoryPage
      knowledgeBaseId={id}
      onBack={handleBack}
      onViewInterview={handleViewInterview}
      onContinueInterview={handleContinueInterview}
    />
  );
}

// 面试详情报告页面包装器
function InterviewDetailPageWrapper() {
  const { sessionId } = useParams<{ sessionId: string }>();
  const { knowledgeBaseId } = useParams<{ knowledgeBaseId?: string }>();
  const navigate = useNavigate();
  const { session } = useAuth();
  const [interview, setInterview] = useState<InterviewDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const backTarget = knowledgeBaseId
    ? `/knowledgebase-interview/${knowledgeBaseId}/interviews`
    : session?.sharedWorkspaceEnabled === false ? ROUTES.jobAssistant : '/interviews';

  useEffect(() => {
    if (!sessionId) {
      navigate(backTarget);
      return;
    }
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    setLoading(true);
    setError('');
    const load = async () => {
      try {
        const detail = await historyApi.getInterviewDetail(sessionId);
        if (cancelled) return;
        setInterview(detail);
        setError('');
        if (detail.evaluateStatus === 'PENDING' || detail.evaluateStatus === 'PROCESSING') {
          timer = setTimeout(load, 3000);
        }
      } catch {
        if (!cancelled) setError('加载面试详情失败');
      } finally {
        if (!cancelled) setLoading(false);
      }
    };
    void load();
    return () => {
      cancelled = true;
      if (timer) clearTimeout(timer);
    };
  }, [sessionId, navigate, backTarget]);

  if (loading) {
    return (
      <div className="flex items-center justify-center min-h-[50vh]">
        <Loader2 className="w-8 h-8 text-primary-500 animate-spin" />
      </div>
    );
  }

  if (error || !interview) {
    return (
      <div className="flex items-center justify-center min-h-[50vh]">
        <div className="text-center">
          <p className="text-red-500 mb-4">{error || '面试记录不存在'}</p>
          <button
            onClick={() => navigate(backTarget)}
            className="px-5 py-2 bg-primary-500 text-white rounded-lg hover:bg-primary-600"
          >
            返回面试记录
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="max-w-4xl mx-auto">
      <div className="flex items-center gap-3 mb-6">
        <button
          onClick={() => navigate(backTarget)}
          aria-label={knowledgeBaseId
            ? '返回知识库面试记录'
            : session?.sharedWorkspaceEnabled === false ? '返回求职助手' : '返回面试记录'}
          className="p-2 text-slate-400 hover:text-slate-600 hover:bg-slate-100 rounded-lg transition-colors"
        >
          <svg className="w-5 h-5" fill="none" viewBox="0 0 24 24" stroke="currentColor">
            <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M15 19l-7-7 7-7" />
          </svg>
        </button>
        <h1 className="text-xl font-bold text-slate-900 dark:text-white">
          面试详情 #{sessionId!.slice(-8)}
        </h1>
      </div>
      <InterviewDetailPanel interview={interview} />
    </div>
  );
}
function KnowledgeBaseManagePageWrapper() {
  const navigate = useNavigate();
  const canManage = useAuth().session?.account?.role === 'ADMIN';
  return (
    <KnowledgeBaseManagePage
      onUpload={canManage ? () => navigate(ROUTES.knowledgebaseUpload) : undefined}
      onChat={() => navigate(ROUTES.knowledgebaseChat)}
    />
  );
}

// 知识库问答页面包装器
function KnowledgeBaseQueryPageWrapper() {
  const navigate = useNavigate();
  const canManage = useAuth().session?.account?.role === 'ADMIN';
  return (
    <KnowledgeBaseQueryPage
      onBack={() => navigate(ROUTES.knowledgebase)}
      onUpload={canManage ? () => navigate(ROUTES.knowledgebaseUpload) : undefined}
    />
  );
}

export default App;
