import { useState, useEffect, useCallback } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { motion } from 'framer-motion';
import { FileText, Loader2, RefreshCw, Sparkles } from 'lucide-react';
import { type SkillDTO } from '../api/skill';
import { interviewApi, type TextSessionMeta } from '../api/interview';
import InterviewConfigForm from '../components/InterviewConfigForm';
import { getTemplateName } from '../utils/interview';
import { getScoreTextColor } from '../utils/score';
import { formatDateTime } from '../utils/date';
import { useInterviewConfig } from '../hooks/useInterviewConfig';
import {ROUTES} from '../constants/routes';

// 统一的面试记录项
interface RecentInterviewItem {
  id: string;
  title: string;
  status: string;
  evaluateStatus?: string | null;
  overallScore: number | null;
  createdAt: string;
}

export default function InterviewHubPage() {
  const navigate = useNavigate();

  const config = useInterviewConfig({ autoLoad: false });
  const [mode, setMode] = useState<'STATIC' | 'ADAPTIVE'>('STATIC');

  // === 最近面试记录 ===
  const [recentInterviews, setRecentInterviews] = useState<RecentInterviewItem[]>([]);
  const [loadingRecent, setLoadingRecent] = useState(false);

  const loadRecentInterviews = useCallback(async (allSkills: SkillDTO[]) => {
    setLoadingRecent(true);
    try {
      const textSessions = await interviewApi.listSessions().catch(() => [] as TextSessionMeta[]);

      const items: RecentInterviewItem[] = textSessions.map(s => ({
        id: s.sessionId,
        title: getTemplateName(s.skillId, allSkills),
        status: s.status,
        evaluateStatus: s.evaluateStatus,
        overallScore: s.overallScore,
        createdAt: s.createdAt,
      }));

      items.sort((a, b) => new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime());
      setRecentInterviews(items.slice(0, 5));
    } catch (err) {
      console.error('Failed to load recent interviews:', err);
    } finally {
      setLoadingRecent(false);
    }
  }, []);

  // 初始加载：skills 和 resumes 并行，再用 skills 加载面试记录
  useEffect(() => {
    const init = async () => {
      const [skills] = await Promise.all([config.loadSkills(), config.loadResumes()]);
      await loadRecentInterviews(skills);
    };
    init();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const handleStart = () => {
    if (config.isCustomStartDisabled) {
      return;
    }

    navigate(ROUTES.interviewCreate(crypto.randomUUID()), {
      state: {
        resumeId: config.resumeId,
        interviewConfig: {
          mode,
          skillId: config.skillId,
          difficulty: config.difficulty,
          questionCount: config.questionCount,
          jdText: config.isCustomSkill ? config.parsedCustomJdText : undefined,
          customCategories: config.isCustomSkill ? config.customCategories : undefined,
        },
      },
    });
  };

  return (
    <div className="max-w-5xl mx-auto">
      {/* 页面标题 */}
      <div className="mb-8">
        <h1 className="text-2xl font-bold text-slate-800 dark:text-white flex items-center gap-3">
          <Sparkles className="w-7 h-7 text-primary-500" />
          模拟面试
        </h1>
        <p className="text-slate-500 dark:text-slate-400 mt-1">选择面试方向，快速开始练习</p>
      </div>

      {/* 配置区域 */}
      <div className="bg-white dark:bg-slate-800 rounded-2xl shadow-sm border border-slate-100 dark:border-slate-700 p-4 sm:p-6 mb-8">
        <fieldset className="mb-6 min-w-0">
          <legend className="mb-3 text-sm font-semibold text-slate-700 dark:text-slate-200">面试模式</legend>
          <div className="grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2">
            {([
              { value: 'STATIC', label: '固定题目', description: '按设定题数逐题作答，交卷后查看报告' },
              { value: 'ADAPTIVE', label: 'AI 动态追问', description: '根据回答深入追问，逐轮反馈并生成报告' },
            ] as const).map(option => <label key={option.value}
              className={'flex min-w-0 cursor-pointer items-start gap-3 rounded-xl border-2 p-3 transition-colors ' + (mode === option.value
                ? 'border-primary-500 bg-primary-50/80 dark:bg-primary-900/20'
                : 'border-slate-200 dark:border-slate-700 hover:border-primary-300 dark:hover:border-primary-600')}>
              <input type="radio" name="interview-mode" value={option.value} checked={mode === option.value}
                onChange={() => setMode(option.value)} className="mt-1 shrink-0 accent-primary-600" />
              <span className="min-w-0 text-sm [overflow-wrap:anywhere]">
                <span className="block font-semibold text-slate-800 dark:text-slate-100">{option.label}</span>
                <span className="mt-1 block text-xs text-slate-500 dark:text-slate-400">{option.description}</span>
              </span>
            </label>)}
          </div>
          {mode === 'ADAPTIVE' && <p className="mt-2 text-xs text-slate-500 dark:text-slate-400">动态模式按考点推进，题目数量由追问过程决定。</p>}
        </fieldset>
        <InterviewConfigForm config={config} wide />

        {/* 开始面试按钮 */}
        <div className="mt-6 pt-6 border-t border-slate-100 dark:border-slate-700">
          <motion.button
            onClick={handleStart}
            whileHover={{ scale: 1.01 }}
            whileTap={{ scale: 0.99 }}
            disabled={config.isCustomStartDisabled}
            className="w-full px-6 py-3 rounded-xl font-semibold text-sm transition-all
              bg-gradient-to-r from-primary-500 to-primary-600 hover:from-primary-600 hover:to-primary-700
              text-white shadow-lg shadow-primary-500/25 disabled:opacity-50 disabled:cursor-not-allowed"
          >
            {mode === 'ADAPTIVE' ? '开始动态面试' : '开始文字面试'}
          </motion.button>
        </div>
      </div>

      {/* 最近面试记录 */}
      <div className="bg-white dark:bg-slate-800 rounded-2xl shadow-sm border border-slate-100 dark:border-slate-700 p-6">
        <div className="flex items-center justify-between mb-4">
          <h2 className="text-lg font-bold text-slate-800 dark:text-white">最近面试记录</h2>
          <Link
            to="/interviews"
            className="text-sm text-primary-500 hover:text-primary-600 font-medium transition-colors"
          >
            查看全部
          </Link>
        </div>

        {loadingRecent ? (
          <div className="flex items-center justify-center py-10">
            <Loader2 className="w-6 h-6 text-primary-500 animate-spin" />
          </div>
        ) : recentInterviews.length === 0 ? (
          <div className="text-center py-10">
            <p className="text-slate-400 dark:text-slate-500 text-sm">暂无面试记录，选择方向开始第一次面试吧</p>
          </div>
        ) : (
          <div className="space-y-2">
            {recentInterviews.map((item, index) => {
              const isCompleted = item.evaluateStatus === 'COMPLETED' || item.status === 'EVALUATED';
              const isEvaluating = item.evaluateStatus === 'PENDING' || item.evaluateStatus === 'PROCESSING';
              return (
                <motion.div
                  key={item.id}
                  initial={{ opacity: 0, y: 10 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ delay: index * 0.05 }}
                  onClick={() => navigate(`/interviews/${item.id}`)}
                  className="flex items-center gap-4 p-4 rounded-xl hover:bg-slate-50 dark:hover:bg-slate-700/50 transition-colors cursor-pointer group"
                >
                  {/* 类型图标 */}
                  <div className={`w-10 h-10 rounded-xl flex items-center justify-center flex-shrink-0 bg-blue-100 dark:bg-blue-900/30 text-blue-600 dark:text-blue-400`}>
                    <FileText className="w-5 h-5" />
                  </div>

                  {/* 信息 */}
                  <div className="flex-1 min-w-0">
                    <div className="flex items-center gap-2">
                      <span className="font-medium text-sm text-slate-800 dark:text-white truncate">{item.title}</span>
                      <span className={`px-2 py-0.5 rounded text-[0.625rem] font-medium bg-blue-50 dark:bg-blue-900/20 text-blue-600 dark:text-blue-400`}>
                        文字
                      </span>
                    </div>
                    <div className="flex items-center gap-3 mt-1">
                      <span className="text-xs text-slate-400 dark:text-slate-500">
                        {formatDateTime(item.createdAt)}
                      </span>
                      {isEvaluating && (
                        <span className="flex items-center gap-1 text-xs text-blue-500">
                          <RefreshCw className="w-3 h-3 animate-spin" /> 评估中
                        </span>
                      )}
                      {isCompleted && item.overallScore !== null && (
                        <span className="text-xs text-slate-600 dark:text-slate-300">
                          得分 <span className={`font-bold ${getScoreTextColor(item.overallScore!)}`}>{item.overallScore}</span>
                        </span>
                      )}
                    </div>
                  </div>

                  {/* 箭头 */}
                  <svg className="w-4 h-4 text-slate-300 dark:text-slate-600 group-hover:text-primary-500 group-hover:translate-x-0.5 transition-all flex-shrink-0" viewBox="0 0 24 24" fill="none">
                    <polyline points="9,18 15,12 9,6" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"/>
                  </svg>
                </motion.div>
              );
            })}
          </div>
        )}
      </div>

    </div>
  );
}
