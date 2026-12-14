import {Link, matchPath, Outlet, useLocation, useNavigate} from 'react-router-dom';
import {motion} from 'framer-motion';
import {BookOpen, BriefcaseBusiness, Calendar, ChevronDown, ChevronRight, ChevronsLeft, ChevronsRight, Database, FileStack, LogOut, MessageSquare, Moon, Settings, ShieldCheck, Sparkles, Sun, UserRound, Users, Workflow,} from 'lucide-react';
import {useTheme} from '../hooks/useTheme';
import {useEffect, useRef, useState} from 'react';
import UnifiedInterviewModal, {type UnifiedInterviewConfig} from './UnifiedInterviewModal';
import {ROUTE_PATTERNS, ROUTES} from '../constants/routes';
import {ROLE_HOME, ROLE_NAMES, useAuth} from '../auth/AuthContext';
import {getErrorMessage} from '../api/request';

interface NavItem {
  id: string;
  path: string;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
  description?: string;
}

interface NavGroup {
  id: string;
  title: string;
  items: NavItem[];
}

/**
 * 页面切换动画的分组键：同一模块内的子路由（会话切换、创建/进行中的面试）共用一个 key，
 * 避免每次切会话都把整页卸载重建造成闪烁和重复拉取。
 */
function routeGroupKey(pathname: string) {
  const within = (base: string) => pathname === base || pathname.startsWith(`${base}/`);
  if (within(ROUTES.knowledgebaseChat)) return 'knowledgebase-chat';
  if (within(ROUTES.knowledgebase)) return 'knowledgebase';
  if (within(ROUTES.messages)) return 'messages';
  if (within(ROUTES.interview)) return 'interview';
  if (within('/interview-hub')) return 'interview';
  if (within(ROUTES.resumeHistory)) return 'history';
  if (within(ROUTES.jobPlaza)) return 'jobs';
  return pathname;
}

export default function Layout() {
  const location = useLocation();
  const currentPath = location.pathname;
  const {session, logout} = useAuth();
  const account = session?.account;
  const candidate = account?.role === 'CANDIDATE';
  const administrator = account?.role === 'ADMIN';
  const enabled = candidate && session?.sharedWorkspaceEnabled;
  const hireuRoute = currentPath === ROUTES.profile
    || currentPath === ROUTES.resumeUpload
    || currentPath === ROUTES.resumeHistory
    || currentPath.startsWith(`${ROUTES.resumeHistory}/`)
    || currentPath === ROUTES.jobPlaza
    || currentPath === ROUTES.jobAssistant
    || currentPath.startsWith(`${ROUTES.jobPlaza}/`)
    || Boolean(matchPath(ROUTE_PATTERNS.interviewSession, currentPath))
    || Boolean(matchPath(ROUTE_PATTERNS.interviewDetail, currentPath))
    || currentPath === ROUTES.messages
    || currentPath.startsWith(`${ROUTES.messages}/`)
    || currentPath === ROUTES.knowledgebase
    || currentPath === ROUTES.knowledgebaseChat;
  const legacyWorkspaceBlocked = candidate && !enabled && !hireuRoute;
  const [loggingOut, setLoggingOut] = useState(false);
  const [logoutError, setLogoutError] = useState('');
  const [sidebarCollapsed, setSidebarCollapsed] = useState(() => localStorage.getItem('hireu.sidebar-collapsed') === 'true');
  const [accountMenuOpen, setAccountMenuOpen] = useState(false);
  const accountMenuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    localStorage.setItem('hireu.sidebar-collapsed', String(sidebarCollapsed));
  }, [sidebarCollapsed]);

  useEffect(() => {
    const closeMenus = (event: PointerEvent) => {
      const target = event.target as Node;
      if (!accountMenuRef.current?.contains(target)) setAccountMenuOpen(false);
    };
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setAccountMenuOpen(false);
    };
    document.addEventListener('pointerdown', closeMenus);
    document.addEventListener('keydown', closeOnEscape);
    return () => {
      document.removeEventListener('pointerdown', closeMenus);
      document.removeEventListener('keydown', closeOnEscape);
    };
  }, []);

  useEffect(() => setAccountMenuOpen(false), [currentPath]);

  async function signOut() {
    setLoggingOut(true);
    setLogoutError('');
    try { await logout(); }
    catch (error) { setLogoutError(getErrorMessage(error)); }
    finally { setLoggingOut(false); }
  }
  const {theme, toggleTheme} = useTheme();
  const navigate = useNavigate();
  const [interviewModalPreset, setInterviewModalPreset] = useState<{
    defaultResumeId?: number;
    title: string;
    subtitle: string;
    startButtonText: string;
  } | null>(null);

  const openInterviewModalWithResume = (resumeId: number) => {
    setInterviewModalPreset({
      defaultResumeId: resumeId,
      title: '开始模拟面试',
      subtitle: '配置面试参数，开始练习',
      startButtonText: '开始面试',
    });
  };

  const handleInterviewStart = (config: UnifiedInterviewConfig) => {
    setInterviewModalPreset(null);
    navigate(ROUTES.interviewCreate(crypto.randomUUID()), {
      state: {
        resumeId: config.resumeId,
        interviewConfig: {
          skillId: config.skillId,
          difficulty: config.difficulty,
          questionCount: config.questionCount,
          mode: config.mode,
          jdText: config.customJdText,
          customCategories: config.customCategories,
        },
      },
    });
  };

  // 按业务模块组织的导航项
  const navGroups: NavGroup[] = [
    {
      id: 'interview',
      title: '面试准备',
      items: [
        { id: 'resumes', path: '/history', label: '简历管理', icon: FileStack, description: '管理简历，AI 分析' },
        { id: 'interview-hub', path: '/interview-hub', label: '模拟面试', icon: Sparkles, description: '文字面试练习' },
        { id: 'interviews', path: '/interviews', label: '面试记录', icon: Users, description: '查看面试历史' },
        { id: 'interview-schedule', path: '/interview-schedule', label: '面试日程', icon: Calendar, description: '管理面试安排' },
      ],
    },
  ];
  const visibleNavGroups: NavGroup[] = [
    ...(candidate ? [...navGroups, {
        id: 'jobs',
        title: '求职',
        items: [
          { id: 'jobs', path: ROUTES.jobPlaza, label: '招聘广场', icon: BriefcaseBusiness },
          { id: 'job-assistant', path: ROUTES.jobAssistant, label: '求职助手', icon: Sparkles },
          { id: 'messages', path: ROUTES.messages, label: '沟通消息', icon: MessageSquare },
        ],
      }]
      : account?.role === 'HR' ? [{
          id: 'hr',
          title: '招聘管理',
          items: [
            { id: 'hr-jobs', path: ROLE_HOME.HR, label: '岗位管理', icon: BriefcaseBusiness, description: '发布和维护岗位' },
            { id: 'hr-resumes', path: ROUTES.hrResumePlaza, label: '简历广场', icon: Users },
            { id: 'recruiting-assistant', path: ROUTES.recruitingAssistant, label: '招聘助手', icon: Sparkles },
            { id: 'messages', path: ROUTES.messages, label: '沟通消息', icon: MessageSquare },
          ],
        }]
        : administrator ? [{
            id: 'admin',
            title: '平台管理',
            items: [
              { id: 'admin-accounts', path: ROLE_HOME.ADMIN, label: '账号管理', icon: ShieldCheck, description: '管理平台账号' },
              { id: 'admin-models', path: ROUTES.adminModels, label: '模型供应商', icon: Settings },
            ],
          }]
          : []),
    ...(candidate || administrator ? [{
      id: 'knowledge',
      title: '知识库',
      items: [
        { id: 'kb-library', path: ROUTES.knowledgebase, label: administrator ? '知识库管理' : '全局知识库', icon: Database },
        { id: 'chat', path: ROUTES.knowledgebaseChat, label: '问答助手', icon: MessageSquare },
        ...(administrator || enabled ? [{
          id: 'kb-interview', path: ROUTES.knowledgebaseInterview, label: administrator ? '题库管理' : '知识库面试', icon: BookOpen,
        }] : []),
      ],
    }] : []),
    {
      id: 'account',
      title: '账号',
      items: [{ id: 'profile', path: ROUTES.profile, label: '个人中心', icon: UserRound }],
    },
  ];

  // 判断当前页面是否匹配导航项
  const isActive = (path: string) => {
    if (path.startsWith('#')) return false;
    if (path === '/history') {
      return currentPath === '/history'
        || currentPath === '/'
        || currentPath.startsWith('/history/')
        || currentPath === '/upload';
    }
    if (path === '/interview-hub') {
      return currentPath === '/interview-hub'
        || currentPath === ROUTES.interview
        || currentPath.startsWith('/interview/');
    }
    if (path === ROUTES.knowledgebase) {
      return currentPath === ROUTES.knowledgebase || currentPath === ROUTES.knowledgebaseUpload;
    }
    if (path === ROLE_HOME.HR || path === ROLE_HOME.ADMIN) return currentPath === path;
    return currentPath === path || currentPath.startsWith(`${path}/`);
  };

  return (
    <div className="flex min-h-screen bg-gradient-to-br from-slate-50 to-indigo-50 dark:from-slate-900 dark:to-slate-800">
      {/* 左侧边栏 */}
      <aside className={`fixed left-0 top-0 z-50 flex h-screen flex-col border-r border-slate-100 bg-white transition-[width] duration-200 dark:border-slate-700 dark:bg-slate-900 ${sidebarCollapsed ? 'w-20' : 'w-20 md:w-64'}`}>
        {/* Logo */}
        <div className={`flex items-center border-b border-slate-100 dark:border-slate-700 ${sidebarCollapsed ? 'justify-center p-3' : 'justify-center p-3 md:justify-between md:p-6'}`}>
          <Link to={account ? ROLE_HOME[account.role] : "/"} aria-label="HireU 工作台" title="HireU 工作台" className={`flex min-w-0 items-center gap-3 ${sidebarCollapsed ? 'justify-center' : 'justify-center md:justify-start'}`}>
            <div className="w-10 h-10 bg-gradient-to-br from-primary-500 to-primary-600 rounded-xl flex items-center justify-center text-white shadow-lg shadow-primary-500/30">
              <Workflow className="w-5 h-5" aria-hidden="true" />
            </div>
            <div className={`${sidebarCollapsed ? 'hidden' : 'hidden md:block'}`}>
              <span className="text-lg font-bold text-slate-800 dark:text-white tracking-tight block">HireU</span>
              <span className="text-xs text-slate-400 dark:text-slate-500">{account && ROLE_NAMES[account.role]}工作台</span>
            </div>
          </Link>
        </div>

        {/* 导航菜单 */}
        <nav aria-label="主导航" className={`min-h-0 flex-1 overflow-y-auto ${sidebarCollapsed ? 'p-2' : 'p-2 md:p-4'}`}>
          <div className="space-y-6">
            {visibleNavGroups.map((group) => (
              <div key={group.id}>
                <div className={`${sidebarCollapsed ? 'hidden' : 'hidden md:block'} px-3 mb-2`}>
                  <span className="text-xs font-semibold text-slate-400 dark:text-slate-500 uppercase tracking-wider">
                    {group.title}
                  </span>
                </div>
                <div className="space-y-1">
                  {group.items.map((item) => {
                    const active = isActive(item.path);

                    return (
                      <Link
                        key={item.id}
                        to={item.path}
                        aria-label={item.label}
                        title={item.label}
                        className={`group relative flex min-h-11 items-center gap-3 rounded-xl px-1 py-2.5 transition-all duration-200 ${sidebarCollapsed ? 'justify-center' : 'justify-center md:justify-start md:px-3'}
                          ${active
                            ? 'bg-primary-50 dark:bg-primary-900/30 text-primary-600 dark:text-primary-400'
                            : 'text-slate-600 dark:text-slate-400 hover:bg-slate-50 dark:hover:bg-slate-800 hover:text-slate-900 dark:hover:text-white'
                          }`}
                      >
                        <div className={`w-9 h-9 shrink-0 rounded-lg flex items-center justify-center transition-colors
                          ${active
                            ? 'bg-primary-100 dark:bg-primary-900/50 text-primary-600 dark:text-primary-400'
                            : 'bg-slate-100 dark:bg-slate-800 text-slate-500 dark:text-slate-400 group-hover:bg-slate-200 dark:group-hover:bg-slate-700 group-hover:text-slate-700 dark:group-hover:text-white'
                          }`}
                        >
                          <item.icon className="w-5 h-5" />
                        </div>
                        <div className={`${sidebarCollapsed ? 'hidden' : 'hidden md:block'} min-w-0 flex-1`}>
                          <span className={`text-sm block ${active ? 'font-semibold' : 'font-medium'}`}>
                            {item.label}
                          </span>
                          {item.description && (
                            <span className="text-xs text-slate-400 dark:text-slate-500 truncate block">
                              {item.description}
                            </span>
                          )}
                        </div>
                        {active && !sidebarCollapsed && <ChevronRight className="hidden h-4 w-4 text-primary-400 md:block" />}
                      </Link>
                    );
                  })}
                </div>
              </div>
            ))}
          </div>
        </nav>

        <div className={`grid gap-1 border-t border-slate-100 dark:border-slate-700 ${sidebarCollapsed ? 'p-2' : 'p-2 md:p-3'}`}>
          <button type="button" onClick={toggleTheme} aria-label={theme === 'dark' ? '浅色模式' : '深色模式'} title={theme === 'dark' ? '浅色模式' : '深色模式'}
            className={`flex min-h-10 items-center gap-3 rounded-lg text-slate-600 transition-colors hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-800 ${sidebarCollapsed ? 'justify-center px-2' : 'justify-center px-2 md:justify-start md:px-3'}`}>
            {theme === 'dark' ? <Sun className="h-4 w-4 shrink-0" aria-hidden="true" /> : <Moon className="h-4 w-4 shrink-0" aria-hidden="true" />}
            {!sidebarCollapsed && <span className="hidden text-sm font-medium md:inline">{theme === 'dark' ? '浅色模式' : '深色模式'}</span>}
          </button>
          <button type="button" onClick={() => setSidebarCollapsed(value => !value)}
            aria-label={sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'} title={sidebarCollapsed ? '展开' : '收起'}
            className={`flex min-h-10 items-center gap-3 rounded-lg text-slate-600 transition-colors hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-800 ${sidebarCollapsed ? 'justify-center px-2' : 'justify-center px-2 md:justify-start md:px-3'}`}>
            {sidebarCollapsed ? <ChevronsRight className="h-4 w-4 shrink-0" aria-hidden="true" /> : <ChevronsLeft className="h-4 w-4 shrink-0" aria-hidden="true" />}
            {!sidebarCollapsed && <span className="hidden text-sm font-medium md:inline">收起</span>}
          </button>
        </div>
      </aside>

      {/* 主内容区 */}
      <main className={`min-h-screen min-w-0 flex-1 overflow-y-auto pt-14 transition-[margin] duration-200 ${sidebarCollapsed ? 'ml-20' : 'ml-20 md:ml-64'}`}>
        <header className={`fixed right-0 top-0 z-40 flex h-14 items-center justify-end border-b border-slate-200 bg-white/95 px-3 backdrop-blur transition-[left] duration-200 dark:border-slate-700 dark:bg-slate-900/95 sm:px-6 lg:px-10 ${sidebarCollapsed ? 'left-20' : 'left-20 md:left-64'}`}>
          <div className="flex h-full items-center gap-1 sm:gap-2">
            <div className="relative" ref={accountMenuRef}>
              <button type="button" aria-label="打开账号菜单" aria-expanded={accountMenuOpen}
                onClick={() => setAccountMenuOpen(open => !open)}
                className="flex min-h-10 max-w-[12.5rem] items-center gap-2 rounded-lg border border-slate-200 px-2 text-left hover:bg-slate-50 dark:border-slate-700 dark:hover:bg-slate-800 sm:px-3">
                {account?.avatarUrl ? <img className="h-8 w-8 shrink-0 rounded-full object-cover" src={account.avatarUrl} alt="" />
                  : <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-teal-600 text-xs font-semibold text-white">{account?.nickname.slice(0, 1) ?? <UserRound className="size-[0.9375rem]" />}</span>}
                <span className="hidden min-w-0 sm:block">
                  <span className="block truncate text-sm font-medium leading-4 text-slate-800 dark:text-slate-100">{account?.username}</span>
                  <span className="block truncate text-xs leading-4 text-slate-500">{ROLE_NAMES[account?.role ?? 'CANDIDATE']}</span>
                </span>
                <ChevronDown className={`hidden h-4 w-4 shrink-0 text-slate-400 transition-transform sm:block ${accountMenuOpen ? 'rotate-180' : ''}`} aria-hidden="true" />
              </button>
              {accountMenuOpen && <div className="absolute right-0 top-12 z-50 w-[min(15rem,calc(100vw-7rem))] overflow-hidden rounded-xl border border-slate-200 bg-white shadow-lg dark:border-slate-700 dark:bg-slate-900">
                <div className="border-b border-slate-100 px-4 py-3 dark:border-slate-800">
                  <p className="truncate text-sm font-medium text-slate-800 dark:text-slate-100">{account?.nickname}</p>
                  <p className="truncate text-xs text-slate-500">{account?.username}</p>
                </div>
                <Link to={ROUTES.profile} onClick={() => setAccountMenuOpen(false)}
                  className="flex min-h-10 items-center gap-2 px-4 text-sm text-slate-700 hover:bg-slate-50 dark:text-slate-200 dark:hover:bg-slate-800">
                  <UserRound className="h-4 w-4" aria-hidden="true" />个人资料
                </Link>
                <button type="button" onClick={() => void signOut()} disabled={loggingOut}
                  className="flex min-h-10 w-full items-center gap-2 border-t border-slate-100 px-4 text-sm text-red-600 hover:bg-red-50 disabled:opacity-50 dark:border-slate-800 dark:text-red-400 dark:hover:bg-red-950">
                  <LogOut className="h-4 w-4" aria-hidden="true" />{loggingOut ? '正在退出…' : '退出登录'}
                </button>
              </div>}
            </div>
          </div>
        </header>
        <div className="p-2 sm:p-6 lg:p-10">
          <motion.div
            key={routeGroupKey(currentPath)}
            initial={{ opacity: 0, y: 20 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -20 }}
            transition={{ duration: 0.3 }}
          >
            {logoutError && <p role="alert" className="mb-4 text-sm text-red-700 dark:text-red-300">{logoutError}</p>}
            {legacyWorkspaceBlocked ? (
              <section className="max-w-3xl px-3 py-8 sm:px-2">
                <h1 className="text-2xl sm:text-3xl">求职者工作台</h1>
                <p className="mt-3 text-sm text-slate-600 dark:text-slate-300">当前未开放旧版共享资料。可请部署人员为隔离的内部环境启用共享工作台。</p>
              </section>
            ) : <Outlet context={{ openInterviewModalWithResume }} />}
          </motion.div>
        </div>
      </main>

      {/* 统一面试弹窗 */}
      {enabled && <UnifiedInterviewModal
        isOpen={interviewModalPreset !== null}
        onClose={() => setInterviewModalPreset(null)}
        onStart={handleInterviewStart}
        defaultResumeId={interviewModalPreset?.defaultResumeId}
        title={interviewModalPreset?.title || '开始模拟面试'}
        subtitle={interviewModalPreset?.subtitle || '选择面试方向，快速开始'}
        startButtonText={interviewModalPreset?.startButtonText || '开始面试'}
      />}
    </div>
  );
}
