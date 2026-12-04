import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import {
  ArrowUp, Briefcase, CheckCircle2, Download, FileText,
  Loader2, MessageSquare, Phone, UserRound,
} from 'lucide-react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import {
  hireuCommunicationApi,
  type Conversation,
  type ConversationListItem,
  type ConversationMessage,
} from '../api/hireuCommunication';
import {
  educationLevelLabels,
  employmentTypeLabels,
  experienceLevelLabels,
  formatMonthlySalary,
} from '../api/hireuJobs';
import { resumeGenderLabels } from '../api/hireuResume';
import { getErrorMessage } from '../api/request';
import { useAuth } from '../auth/AuthContext';
import Modal from '../components/Modal';
import ResumeFilePicker from '../components/ResumeFilePicker';
import { ROUTES } from '../constants/routes';

const POLL_INTERVAL_MS = 5000;

const eventTypes = new Set([
  'CONTACT_REQUEST', 'CONTACT_ACCEPTED', 'CONTACT_DECLINED', 'RESUME_REQUEST', 'RESUME_ACCEPTED',
  'RESUME_DECLINED', 'RESUME_SHARED', 'NOT_INTERESTED', 'NOT_INTERESTED_CONFIRMED',
]);

const actionBtn = 'inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-slate-200 bg-white px-3 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:opacity-50 dark:border-slate-700 dark:bg-slate-900 dark:text-slate-200 dark:hover:bg-slate-800';
const primaryActionBtn = 'inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-primary-600 px-3 text-xs font-semibold text-white transition-colors hover:bg-primary-700 disabled:opacity-50';
const ghostActionBtn = 'inline-flex min-h-9 items-center gap-1.5 rounded-xl px-2.5 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-100 disabled:opacity-50 dark:text-slate-300 dark:hover:bg-slate-800';

function poll(refresh: (signal: AbortSignal) => Promise<void>) {
  const controller = new AbortController();
  let timer: number | undefined;
  const tick = async () => {
    await refresh(controller.signal);
    if (!controller.signal.aborted) timer = window.setTimeout(() => void tick(), POLL_INTERVAL_MS);
  };
  void tick();
  return () => {
    controller.abort();
    window.clearTimeout(timer);
  };
}

function Avatar({ url, name, sizeClass = 'size-10 text-sm' }: { url: string | null; name: string; sizeClass?: string }) {
  return (
    <span className={`grid shrink-0 place-items-center overflow-hidden rounded-full bg-teal-600 font-semibold text-white ${sizeClass}`}>
      {url ? <img src={url} alt="" className="size-full object-cover" /> : name.slice(0, 1) || <UserRound className="size-4" />}
    </span>
  );
}

export default function MessagesPage() {
  const { conversationId } = useParams();
  const navigate = useNavigate();
  const { session } = useAuth();
  const account = session?.account;
  const id = conversationId === undefined ? null : Number(conversationId);
  const isHr = account?.role === 'HR';
  const [items, setItems] = useState<ConversationListItem[]>([]);
  const [conversation, setConversation] = useState<Conversation | null>(null);
  const [draft, setDraft] = useState('');
  const [listLoading, setListLoading] = useState(true);
  const [detailLoading, setDetailLoading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [listError, setListError] = useState('');
  const [detailError, setDetailError] = useState('');
  const [actionError, setActionError] = useState('');
  const [profileOpen, setProfileOpen] = useState(false);
  const [resumePicker, setResumePicker] = useState<{ conversationId: number; responding: boolean } | null>(null);
  const latestConversation = useRef<Conversation | null>(null);
  const currentId = useRef<number | null>(id);
  currentId.current = id;
  const listRequestId = useRef(0);
  const messagesEndRef = useRef<HTMLSpanElement>(null);
  const lastScrolledMessageId = useRef<number>(0);

  const updateConversation = useCallback((value: Conversation | null) => {
    latestConversation.current = value;
    setConversation(value);
  }, []);

  const loadList = useCallback(async (signal?: AbortSignal) => {
    const requestId = ++listRequestId.current;
    const isCurrent = () => !signal?.aborted && requestId === listRequestId.current;
    try {
      const result = await hireuCommunicationApi.list(signal);
      if (!isCurrent()) return;
      setItems(result);
      setListError('');
    } catch (reason) {
      if (isCurrent()) setListError(getErrorMessage(reason));
    } finally {
      if (isCurrent()) setListLoading(false);
    }
  }, []);

  useEffect(() => poll(loadList), [loadList]);

  useEffect(() => {
    updateConversation(null);
    setDetailError('');
    setActionError('');
    setResumePicker(null);
    // 切会话时清空输入框和已打开的简历弹窗，避免把上一个会话的草稿或资料带到新会话。
    setDraft('');
    setProfileOpen(false);
    lastScrolledMessageId.current = 0;
    if (id === null) return;
    if (!Number.isSafeInteger(id) || id <= 0) return;

    setDetailLoading(true);
    return poll(async signal => {
      const snapshot = latestConversation.current;
      const history = snapshot?.messages;
      const cursor = history ? history[history.length - 1]?.id ?? 0 : undefined;
      try {
        const value = await hireuCommunicationApi.get(id, cursor, signal);
        if (signal.aborted || latestConversation.current !== snapshot) return;
        const incoming = value.messages.filter(message => cursor === undefined || message.id > cursor);
        const messages = incoming.length > 0 ? [...(history ?? []), ...incoming] : history ?? [];
        updateConversation({ ...value, messages });
        setDetailError('');
      } catch (reason) {
        if (!signal.aborted && latestConversation.current === snapshot) setDetailError(getErrorMessage(reason));
      } finally {
        if (!signal.aborted) setDetailLoading(false);
      }
    });
  }, [id, updateConversation]);

  useEffect(() => {
    if (id !== null || items.length === 0) return;
    navigate(ROUTES.messageConversation(items[0].id), { replace: true });
  }, [id, items, navigate]);

  const lastMessageId = conversation?.messages[conversation.messages.length - 1]?.id ?? 0;
  useEffect(() => {
    if (!lastMessageId || lastMessageId === lastScrolledMessageId.current) return;
    lastScrolledMessageId.current = lastMessageId;
    requestAnimationFrame(() => messagesEndRef.current?.scrollIntoView({ block: 'end' }));
  }, [lastMessageId]);

  const selectedId = id;
  const peerContact = useMemo(() => {
    if (!conversation?.contacts) return null;
    return isHr
      ? { phone: conversation.contacts.candidatePhone, wechat: conversation.contacts.candidateWechat }
      : { phone: conversation.contacts.hrPhone, wechat: conversation.contacts.hrWechat };
  }, [conversation, isHr]);

  async function runAction(action: () => Promise<Conversation>, showError: (message: string) => void = setActionError) {
    if (!id || busy) return false;
    const actingId = id;
    setBusy(true);
    setActionError('');
    try {
      const value = await action();
      // 请求期间用户可能已经切到别的会话，此时不能把旧会话结果写回当前页面。
      if (currentId.current !== actingId) return false;
      updateConversation(value);
      void loadList();
      return true;
    } catch (reason) {
      if (currentId.current === actingId) showError(getErrorMessage(reason));
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function sendMessage(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const content = draft.trim();
    if (!id || !content || !conversation?.canSendMessage) return;
    if (await runAction(() => hireuCommunicationApi.send(id, content))) setDraft('');
  }

  function download(blob: Blob, filename: string) {
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = filename;
    anchor.click();
    URL.revokeObjectURL(url);
  }

  async function downloadResume() {
    if (!id || busy) return;
    const actingId = id;
    setBusy(true);
    setActionError('');
    try {
      download(await hireuCommunicationApi.downloadResume(actingId), conversation?.sharedResumeFilename || 'HireU在线简历.pdf');
    } catch (reason) {
      if (currentId.current === actingId) setActionError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  const myMessage = (message: ConversationMessage) => message.senderAccountId === account?.id;
  const error = actionError || detailError || listError;

  return (
    <section
      aria-label="沟通消息"
      className="mx-auto flex h-[calc(100dvh-5rem)] min-h-[26rem] w-full max-w-7xl overflow-hidden rounded-2xl border border-slate-200/80 bg-white shadow-xs dark:border-slate-700/80 dark:bg-slate-900 sm:h-[calc(100dvh-7rem)] lg:h-[calc(100dvh-8.5rem)]"
    >
      {/* 左侧会话列表 */}
      <aside aria-label="沟通会话列表" className="flex w-80 shrink-0 flex-col border-r border-slate-200/80 bg-slate-50/90 dark:border-slate-800 dark:bg-slate-950/60">
        <div className="flex min-h-14 shrink-0 items-center justify-between gap-2 border-b border-slate-200/60 px-4 dark:border-slate-800">
          <h1 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-100">
            <MessageSquare className="size-4 text-primary-600" aria-hidden />
            沟通消息
          </h1>
          {items.length > 0 && (
            <span className="rounded-full bg-slate-200/80 px-2 py-0.5 text-xs font-medium text-slate-600 dark:bg-slate-800 dark:text-slate-300">
              {items.length}
            </span>
          )}
        </div>

        <div className="min-h-0 flex-1 space-y-1 overflow-y-auto p-2">
          {listLoading ? (
            <p role="status" className="px-3 py-4 text-xs text-slate-500">正在加载消息…</p>
          ) : items.length === 0 ? (
            <div className="grid min-h-60 place-content-center gap-3 px-5 text-center">
              <MessageSquare className="mx-auto size-7 text-slate-300 dark:text-slate-600" aria-hidden />
              <p className="text-sm text-slate-500">还没有沟通会话</p>
              <Link
                to={isHr ? ROUTES.hrResumePlaza : ROUTES.jobPlaza}
                className="inline-flex min-h-9 items-center justify-center rounded-xl bg-primary-50 px-3 text-xs font-medium text-primary-700 hover:bg-primary-100 dark:bg-slate-800 dark:text-primary-300"
              >
                {isHr ? '去简历广场看看' : '去招聘广场看看'}
              </Link>
            </div>
          ) : (
            items.map(item => {
              const active = item.id === selectedId;
              return (
                <button
                  key={item.id}
                  type="button"
                  onClick={() => navigate(ROUTES.messageConversation(item.id))}
                  className={`flex w-full items-start gap-3 rounded-xl px-3 py-3 text-left transition-colors ${active
                    ? 'bg-white shadow-xs ring-1 ring-slate-200/90 dark:bg-slate-800 dark:ring-slate-700'
                    : 'hover:bg-slate-200/50 dark:hover:bg-slate-800/60'
                  }`}
                >
                  <Avatar url={item.counterpartAvatarUrl} name={item.counterpartNickname} />
                  <span className="min-w-0 flex-1">
                    <span className="flex items-center justify-between gap-2">
                      <span className="truncate text-sm font-semibold text-slate-900 dark:text-slate-100">
                        {item.counterpartNickname}
                      </span>
                      <time className="shrink-0 text-xs text-slate-400">
                        {new Date(item.updatedAt).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })}
                      </time>
                    </span>
                    <span className="mt-0.5 block truncate text-xs text-slate-500 dark:text-slate-400">
                      {item.jobTitle}
                    </span>
                    <span className="mt-1 block truncate text-xs text-slate-600 dark:text-slate-300">
                      {item.lastMessage}
                    </span>
                    {item.status === 'DECLINED_PENDING' && (
                      <span className="mt-1.5 inline-block rounded-full bg-rose-50 px-2 py-0.5 text-xs text-rose-600 dark:bg-rose-950/60 dark:text-rose-300">
                        等待确认不感兴趣
                      </span>
                    )}
                    {item.status === 'CLOSED' && (
                      <span className="mt-1.5 inline-block rounded-full bg-slate-200/70 px-2 py-0.5 text-xs text-slate-500 dark:bg-slate-700 dark:text-slate-300">
                        沟通已结束
                      </span>
                    )}
                  </span>
                </button>
              );
            })
          )}
        </div>
      </aside>

      {/* 右侧主聊天区 */}
      <div className="flex min-h-0 min-w-0 flex-1 flex-col">
        {!conversation ? (
          <div className="grid flex-1 place-items-center px-6 text-center">
            <div className="max-w-md space-y-2">
              {error && (
                <p role="alert" className="rounded-xl bg-red-50 px-3 py-2 text-xs text-red-700 dark:bg-red-950/50 dark:text-red-300">
                  {error}
                </p>
              )}
              <MessageSquare className="mx-auto size-8 text-slate-300 dark:text-slate-600" aria-hidden />
              <p className="text-sm text-slate-500">{detailLoading ? '正在加载会话…' : '从左侧选择一段对话开始沟通'}</p>
            </div>
          </div>
        ) : (
          <>
            {/* 顶部会话与操作栏 */}
            <header className="flex min-h-14 shrink-0 flex-wrap items-center justify-between gap-3 border-b border-slate-100 px-5 py-2.5 dark:border-slate-800">
              <button
                type="button"
                onClick={() => setProfileOpen(true)}
                aria-label={isHr ? '查看求职者在线简历' : '查看岗位信息'}
                title={isHr ? '点击查看求职者在线简历' : '点击查看岗位详情'}
                className="group flex min-w-0 items-center gap-3 rounded-xl py-1 pr-2 text-left transition-colors hover:bg-slate-50 dark:hover:bg-slate-800/70"
              >
                <Avatar url={conversation.counterpartAvatarUrl} name={conversation.counterpartNickname} sizeClass="size-9 text-xs" />
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-slate-900 dark:text-slate-100">
                    {conversation.counterpartNickname}
                  </p>
                  <p className="flex items-center gap-1.5 truncate text-xs text-slate-500 group-hover:text-primary-600 dark:text-slate-400">
                    {isHr ? <FileText className="size-3.5 shrink-0" aria-hidden /> : <Briefcase className="size-3.5 shrink-0" aria-hidden />}
                    <span className="truncate">{conversation.job.title} · {conversation.job.city}</span>
                  </p>
                </div>
              </button>

              <div className="flex flex-wrap items-center gap-1.5">
                {conversation.actionsUnlocked && (
                  <>
                    {conversation.contactStatus === 'AVAILABLE' && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void runAction(() => hireuCommunicationApi.requestContacts(conversation.id))}
                        className={actionBtn}
                      >
                        <Phone className="size-3.5" aria-hidden />交换联系方式
                      </button>
                    )}
                    {conversation.contactStatus === 'PENDING' && conversation.contactRequestedBy === account?.id && (
                      <span className="rounded-full bg-slate-100 px-2.5 py-1 text-xs text-slate-500 dark:bg-slate-800 dark:text-slate-400">
                        等待对方确认联系方式
                      </span>
                    )}
                    {conversation.contactStatus === 'PENDING' && conversation.contactRequestedBy !== account?.id && (
                      <>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void runAction(() => hireuCommunicationApi.respondContacts(conversation.id, true))}
                          className={primaryActionBtn}
                        >
                          同意交换
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void runAction(() => hireuCommunicationApi.respondContacts(conversation.id, false))}
                          className={ghostActionBtn}
                        >
                          暂不同意
                        </button>
                      </>
                    )}
                    {conversation.resumeStatus === 'AVAILABLE' && isHr && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void runAction(() => hireuCommunicationApi.requestResume(conversation.id))}
                        className={actionBtn}
                      >
                        <FileText className="size-3.5" aria-hidden />申请简历
                      </button>
                    )}
                    {conversation.resumeStatus === 'AVAILABLE' && !isHr && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => setResumePicker({ conversationId: conversation.id, responding: false })}
                        className={actionBtn}
                      >
                        <FileText className="size-3.5" aria-hidden />发送简历
                      </button>
                    )}
                    {conversation.resumeStatus === 'PENDING' && conversation.resumeRequestedBy === account?.id && (
                      <span className="rounded-full bg-slate-100 px-2.5 py-1 text-xs text-slate-500 dark:bg-slate-800 dark:text-slate-400">
                        等待求职者确认简历申请
                      </span>
                    )}
                    {conversation.resumeStatus === 'PENDING' && !isHr && (
                      <>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => setResumePicker({ conversationId: conversation.id, responding: true })}
                          className={primaryActionBtn}
                        >
                          同意分享简历
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void runAction(() => hireuCommunicationApi.respondResume(conversation.id, { accepted: false }))}
                          className={ghostActionBtn}
                        >
                          暂不分享
                        </button>
                      </>
                    )}
                    {conversation.resumeStatus === 'SHARED' && isHr && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void downloadResume()}
                        className={actionBtn}
                      >
                        <Download className="size-3.5" aria-hidden />下载简历
                      </button>
                    )}
                  </>
                )}
                {conversation.status === 'ACTIVE' && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => void runAction(() => hireuCommunicationApi.markNotInterested(conversation.id))}
                    className="inline-flex min-h-9 items-center rounded-xl px-2.5 text-xs font-medium text-rose-600 transition-colors hover:bg-rose-50 disabled:opacity-50 dark:text-rose-300 dark:hover:bg-rose-950/50"
                  >
                    不感兴趣
                  </button>
                )}
              </div>
            </header>

            {/* 状态提示条 */}
            {conversation.actionsUnlocked && conversation.contacts && peerContact && (
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1.5 border-b border-emerald-100 bg-emerald-50/70 px-5 py-2.5 text-xs text-emerald-900 dark:border-emerald-900/50 dark:bg-emerald-950/30 dark:text-emerald-200">
                <span className="inline-flex items-center gap-1.5 font-semibold">
                  <CheckCircle2 className="size-3.5 text-emerald-600 dark:text-emerald-400" aria-hidden />
                  已交换联系方式
                </span>
                {peerContact.phone && <span>手机：{peerContact.phone}</span>}
                {peerContact.wechat && <span>微信：{peerContact.wechat}</span>}
              </div>
            )}

            {conversation.actionMessage && (
              <div
                className={`border-b px-5 py-2.5 text-xs ${conversation.status === 'DECLINED_PENDING'
                  ? 'border-rose-200 bg-rose-50/80 text-rose-800 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
                  : 'border-slate-100 bg-slate-50/80 text-slate-600 dark:border-slate-800 dark:bg-slate-950/40 dark:text-slate-300'
                }`}
              >
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <span>{conversation.actionMessage}</span>
                  {conversation.status === 'DECLINED_PENDING' && conversation.actionMessage.includes('请确认') && (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => void runAction(() => hireuCommunicationApi.confirmClose(conversation.id))}
                      className="inline-flex min-h-8 items-center rounded-lg bg-rose-600 px-3 text-xs font-semibold text-white hover:bg-rose-700 disabled:opacity-50"
                    >
                      确认结束沟通
                    </button>
                  )}
                </div>
              </div>
            )}

            {!conversation.actionsUnlocked && conversation.status === 'ACTIVE' && (
              <div className="border-b border-slate-100 bg-slate-50/60 px-5 py-2 text-xs text-slate-500 dark:border-slate-800 dark:bg-slate-950/30 dark:text-slate-400">
                双方互相回复后，可解锁交换联系方式与简历分享。
              </div>
            )}

            {/* 消息流 */}
            <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5" aria-label="消息记录">
              <div className="mx-auto w-full max-w-3xl space-y-4">
                {conversation.messages.map(message => eventTypes.has(message.messageType) ? (
                  <p
                    key={message.id}
                    className="mx-auto w-fit max-w-[90%] rounded-full bg-slate-100/90 px-3.5 py-1 text-center text-xs text-slate-500 [overflow-wrap:anywhere] dark:bg-slate-800 dark:text-slate-400"
                  >
                    {message.content}
                  </p>
                ) : (
                  <div key={message.id} className={`flex items-end gap-2.5 ${myMessage(message) ? 'justify-end' : 'justify-start'}`}>
                    {!myMessage(message) && (
                      <Avatar url={conversation.counterpartAvatarUrl} name={conversation.counterpartNickname} sizeClass="size-8 text-xs" />
                    )}
                    <div
                      className={`max-w-[78%] rounded-2xl px-4 py-2.5 text-sm leading-relaxed ${myMessage(message)
                        ? 'rounded-br-sm bg-primary-600 text-white shadow-xs'
                        : 'rounded-bl-sm bg-slate-100 text-slate-900 dark:bg-slate-800 dark:text-slate-100'
                      }`}
                    >
                      <p className="whitespace-pre-wrap [overflow-wrap:anywhere]">{message.content}</p>
                      <time className={`mt-1 block text-right text-[0.6875rem] ${myMessage(message) ? 'text-primary-100/90' : 'text-slate-400'}`}>
                        {new Date(message.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}
                      </time>
                    </div>
                  </div>
                ))}
                <span ref={messagesEndRef} />
              </div>
            </div>

            {/* 底部悬浮输入框 */}
            <div className="shrink-0 px-6 pb-4 pt-1">
              <div className="mx-auto w-full max-w-3xl space-y-2">
                {error && (
                  <p role="alert" className="rounded-xl bg-red-50 px-3 py-2 text-xs text-red-700 dark:bg-red-950/50 dark:text-red-300">
                    {error}
                  </p>
                )}
                {conversation.status === 'ACTIVE' ? (
                  <form
                    onSubmit={event => void sendMessage(event)}
                    className="w-full rounded-2xl border border-slate-200/90 bg-white p-2 shadow-sm transition-shadow focus-within:border-primary-400 focus-within:ring-2 focus-within:ring-primary-500/15 dark:border-slate-700 dark:bg-slate-900"
                  >
                    <textarea
                      aria-label="输入消息"
                      rows={1}
                      maxLength={4000}
                      value={draft}
                      onChange={event => setDraft(event.target.value)}
                      onKeyDown={event => {
                        if (event.nativeEvent.isComposing || event.keyCode === 229) return;
                        if (event.key === 'Enter' && !event.shiftKey) {
                          event.preventDefault();
                          event.currentTarget.form?.requestSubmit();
                        }
                      }}
                      disabled={!conversation.canSendMessage || busy}
                      placeholder={conversation.canSendMessage ? '输入消息…' : '等待对方回复后再发送'}
                      className="w-full min-w-0 resize-none border-0 bg-transparent px-2.5 py-2 text-sm leading-relaxed text-slate-900 placeholder:text-slate-400 focus:outline-none disabled:cursor-not-allowed disabled:opacity-60 dark:text-slate-100 [field-sizing:content] max-h-36"
                    />
                    <div className="flex items-center justify-between gap-2 px-1.5 pt-1">
                      <span className="text-xs text-slate-400">
                        {conversation.canSendMessage ? 'Enter 发送 · Shift+Enter 换行' : '对方回复后即可继续发送'}
                      </span>
                      <button
                        type="submit"
                        disabled={!conversation.canSendMessage || busy || !draft.trim()}
                        aria-label="发送消息"
                        title="发送（Enter）"
                        className="ml-auto inline-flex size-9 shrink-0 items-center justify-center rounded-full bg-slate-900 text-white transition-colors hover:bg-primary-600 disabled:bg-slate-200 disabled:text-slate-400 dark:bg-primary-600 dark:hover:bg-primary-500 dark:disabled:bg-slate-800 dark:disabled:text-slate-600"
                      >
                        {busy ? <Loader2 className="size-4 animate-spin" aria-hidden /> : <ArrowUp className="size-4" aria-hidden />}
                      </button>
                    </div>
                  </form>
                ) : (
                  <p className="rounded-xl bg-slate-50 px-4 py-3 text-center text-xs text-slate-500 dark:bg-slate-800/60 dark:text-slate-400">
                    该沟通已结束，历史消息仅供查看。
                  </p>
                )}
              </div>
            </div>
          </>
        )}
      </div>

      {resumePicker && resumePicker.conversationId === id && (
        <ResumeFilePicker
          busy={busy}
          onClose={() => setResumePicker(null)}
          onSend={(resumeId, showError) => runAction(() => resumePicker.responding
            ? hireuCommunicationApi.respondResume(resumePicker.conversationId, { accepted: true, resumeId })
            : hireuCommunicationApi.shareResume(resumePicker.conversationId, resumeId), showError)}
        />
      )}

      <Modal open={profileOpen} title={isHr ? '求职者在线简历' : '岗位信息'} onClose={() => setProfileOpen(false)} widthClass="max-w-3xl">
        {isHr && conversation?.counterpartResume ? (
          <div className="grid max-h-[70vh] min-w-0 grid-cols-1 gap-5 overflow-y-auto pr-1 [overflow-wrap:anywhere]">
            <div>
              <h3 className="text-lg font-semibold text-slate-900 dark:text-slate-50">
                {conversation.counterpartResume.fullName || conversation.counterpartResume.nickname}
              </h3>
              <p className="mt-1 text-sm text-slate-500">
                {conversation.counterpartResume.gender ? resumeGenderLabels[conversation.counterpartResume.gender] : ''}
                {conversation.counterpartResume.age ? ` · ${conversation.counterpartResume.age}岁` : ''}
              </p>
            </div>
            <section><h4 className="text-sm font-semibold">求职意向</h4><p className="mt-2 text-sm text-slate-600 dark:text-slate-300">{conversation.counterpartResume.jobIntentions.join(' · ')}</p></section>
            <section><h4 className="text-sm font-semibold">技能标签</h4><p className="mt-2 text-sm text-slate-600 dark:text-slate-300">{conversation.counterpartResume.skillTags.join(' · ') || '暂未填写'}</p></section>
            <section>
              <h4 className="text-sm font-semibold">工作经历</h4>
              <div className="mt-2 grid gap-3">
                {conversation.counterpartResume.workExperiences.map((item, index) => (
                  <div key={index} className="border-l-2 border-slate-200 pl-3 dark:border-slate-700">
                    <p className="font-medium">{item.position} · {item.company}</p>
                    <p className="mt-1 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p>
                  </div>
                ))}
              </div>
            </section>
            <section>
              <h4 className="text-sm font-semibold">项目经历</h4>
              <div className="mt-2 grid gap-3">
                {conversation.counterpartResume.projectExperiences.map((item, index) => (
                  <div key={index} className="border-l-2 border-slate-200 pl-3 dark:border-slate-700">
                    <p className="font-medium">{item.name}</p>
                    <p className="mt-1 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p>
                  </div>
                ))}
              </div>
            </section>
            <section>
              <h4 className="text-sm font-semibold">教育经历</h4>
              <div className="mt-2 grid gap-2">
                {conversation.counterpartResume.educationExperiences.map((item, index) => (
                  <p key={index} className="text-sm text-slate-600 dark:text-slate-300">
                    {[item.school, item.major, item.degree].filter(Boolean).join(' · ')}
                  </p>
                ))}
              </div>
            </section>
          </div>
        ) : !isHr && conversation?.job ? (
          <div className="grid max-h-[70vh] gap-4 overflow-y-auto pr-1">
            <div>
              <h3 className="text-lg font-semibold text-slate-900 dark:text-slate-50">{conversation.job.title}</h3>
              <p className="mt-1 font-semibold text-rose-600">{formatMonthlySalary(conversation.job)}</p>
            </div>
            <p className="text-sm text-slate-600 dark:text-slate-300">
              {employmentTypeLabels[conversation.job.employmentType]} · {conversation.job.city} · {experienceLevelLabels[conversation.job.experienceLevel]} · {educationLevelLabels[conversation.job.educationLevel]}
            </p>
            <p className="whitespace-pre-wrap text-sm leading-7 text-slate-700 dark:text-slate-300">{conversation.job.description}</p>
          </div>
        ) : (
          <p className="text-sm text-slate-500">当前没有可查看的信息。</p>
        )}
      </Modal>
    </section>
  );
}
