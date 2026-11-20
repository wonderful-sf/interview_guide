import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { ArrowLeft, Download, MessageSquare, Send, UserRound } from 'lucide-react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { hireuCommunicationApi, type Conversation, type ConversationListItem, type ConversationMessage } from '../api/hireuCommunication';
import { educationLevelLabels, employmentTypeLabels, experienceLevelLabels, formatMonthlySalary } from '../api/hireuJobs';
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
  const listRequestId = useRef(0);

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
    setResumePicker(null);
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
    const desktop = window.matchMedia('(min-width: 64rem)');
    const openFirst = () => {
      if (desktop.matches) navigate(ROUTES.messageConversation(items[0].id), { replace: true });
    };
    openFirst();
    desktop.addEventListener('change', openFirst);
    return () => desktop.removeEventListener('change', openFirst);
  }, [id, items, navigate]);

  const selectedId = id;
  const peerContact = useMemo(() => {
    if (!conversation?.contacts) return null;
    return isHr
      ? { phone: conversation.contacts.candidatePhone, wechat: conversation.contacts.candidateWechat }
      : { phone: conversation.contacts.hrPhone, wechat: conversation.contacts.hrWechat };
  }, [conversation, isHr]);

  async function runAction(action: () => Promise<Conversation>, showError: (message: string) => void = setActionError) {
    if (!id || busy) return false;
    setBusy(true);
    setActionError('');
    try {
      updateConversation(await action());
      void loadList();
      return true;
    } catch (reason) {
      showError(getErrorMessage(reason));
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
    setBusy(true);
    setActionError('');
    try {
      download(await hireuCommunicationApi.downloadResume(id), conversation?.sharedResumeFilename || 'HireU在线简历.pdf');
    } catch (reason) {
      setActionError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  const myMessage = (message: ConversationMessage) => message.senderAccountId === account?.id;
  const error = actionError || detailError || listError;

  return <section className="mx-auto flex min-h-[calc(100dvh-7.5rem)] w-full max-w-7xl min-w-0 flex-col px-2 py-3 sm:px-2 sm:py-5">
    <div className="mb-3 flex items-center justify-between gap-3">
      <h1 className="flex items-center gap-2 text-xl font-semibold text-slate-900 dark:text-slate-50"><MessageSquare className="size-[1.25rem]" />沟通消息</h1>
      {selectedId !== null && <button type="button" onClick={() => navigate(ROUTES.messages)} className="inline-flex min-h-9 items-center gap-2 rounded-lg px-3 text-sm text-slate-600 hover:bg-white dark:text-slate-300 dark:hover:bg-slate-800 lg:hidden"><ArrowLeft className="size-[1rem]" />消息列表</button>}
    </div>

    {error && <p className="mb-3 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
    <div className="grid min-h-[min(38.75rem,calc(100dvh-11rem))] flex-1 overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm dark:border-slate-700 dark:bg-slate-900 lg:grid-cols-[minmax(14rem,0.8fr)_minmax(0,2fr)]">
      <aside className={`${selectedId !== null ? 'hidden lg:flex' : 'flex'} min-h-0 flex-col border-r border-slate-200 dark:border-slate-700`}>
        <div className="border-b border-slate-200 px-4 py-4 dark:border-slate-700">
          <h2 className="text-sm font-semibold text-slate-900 dark:text-slate-50">会话</h2>
        </div>
        <div className="min-h-0 flex-1 overflow-y-auto">
          {listLoading ? <p className="p-4 text-sm text-slate-500">正在加载消息…</p>
            : items.length === 0 ? <div className="grid min-h-56 place-content-center gap-3 px-5 text-center">
              <MessageSquare className="mx-auto text-slate-400 size-[1.625rem]" />
              <p className="text-sm text-slate-500">还没有沟通会话</p>
              <Link to={isHr ? ROUTES.hrResumePlaza : ROUTES.jobPlaza} className="text-sm font-medium text-primary-700 hover:underline dark:text-primary-300">{isHr ? '查看简历广场' : '浏览招聘广场'}</Link>
            </div> : items.map(item => <button key={item.id} type="button" onClick={() => navigate(ROUTES.messageConversation(item.id))}
              className={`flex min-h-[5.25rem] w-full items-start gap-3 border-b border-slate-100 px-4 py-4 text-left hover:bg-slate-50 dark:border-slate-800 dark:hover:bg-slate-800 ${item.id === selectedId ? 'bg-primary-50/70 dark:bg-primary-950/30' : ''}`}>
              <span className="grid size-10 shrink-0 place-items-center overflow-hidden rounded-full bg-teal-600 text-sm font-semibold text-white">
                {item.counterpartAvatarUrl ? <img src={item.counterpartAvatarUrl} alt="" className="size-full object-cover" /> : item.counterpartNickname.slice(0, 1) || <UserRound className="size-[1rem]" />}
              </span>
              <span className="min-w-0 flex-1">
                <span className="flex items-center justify-between gap-2">
                  <span className="truncate text-sm font-semibold text-slate-900 dark:text-slate-50">{item.counterpartNickname}</span>
                  <time className="shrink-0 text-xs text-slate-400">{new Date(item.updatedAt).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })}</time>
                </span>
                <span className="mt-1 block truncate text-xs text-slate-500">{item.jobTitle}</span>
                <span className="mt-1 block truncate text-sm text-slate-500 dark:text-slate-400">{item.lastMessage}</span>
                {item.status === 'DECLINED_PENDING' && <span className="mt-1 block text-xs text-rose-600 dark:text-rose-300">等待确认不感兴趣</span>}
                {item.status === 'CLOSED' && <span className="mt-1 block text-xs text-slate-500 dark:text-slate-400">沟通已结束</span>}
              </span>
            </button>)}
        </div>
      </aside>

      <main className={`${selectedId === null ? 'hidden lg:flex' : 'flex'} min-h-0 min-w-0 flex-col`}>
        {!conversation ? <div className="grid flex-1 place-items-center px-5 text-center text-sm text-slate-500">{detailLoading ? '正在加载会话…' : '选择会话查看消息'}</div>
          : <>
            <header className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 px-4 py-3 dark:border-slate-700 sm:px-5">
              <div className="flex min-w-0 items-center gap-3">
                <button type="button" onClick={() => setProfileOpen(true)} aria-label={isHr ? '查看求职者在线简历' : '查看岗位信息'}
                  className="grid size-10 shrink-0 place-items-center overflow-hidden rounded-full bg-teal-600 text-sm font-semibold text-white focus-visible:outline focus-visible:outline-2 focus-visible:outline-primary-600">
                  {conversation.counterpartAvatarUrl ? <img src={conversation.counterpartAvatarUrl} alt="" className="size-full object-cover" /> : conversation.counterpartNickname.slice(0, 1) || <UserRound className="size-[1rem]" />}
                </button>
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-slate-900 dark:text-slate-50">{conversation.counterpartNickname}</p>
                  <p className="truncate text-xs text-slate-500">{conversation.job.title} · {conversation.job.city}</p>
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {conversation.actionsUnlocked && <>
                  {conversation.contactStatus === 'AVAILABLE' && <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.requestContacts(conversation.id))}
                    className="min-h-9 rounded-lg border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">交换联系方式</button>}
                  {conversation.contactStatus === 'PENDING' && conversation.contactRequestedBy === account?.id && <span className="text-xs text-slate-500">等待对方确认联系方式</span>}
                  {conversation.contactStatus === 'PENDING' && conversation.contactRequestedBy !== account?.id && <>
                    <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.respondContacts(conversation.id, true))} className="min-h-9 rounded-lg bg-primary-600 px-3 text-sm font-semibold text-white disabled:opacity-50">同意交换</button>
                    <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.respondContacts(conversation.id, false))} className="min-h-9 rounded-lg px-2 text-sm text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-800">暂不同意</button>
                  </>}
                  {conversation.resumeStatus === 'AVAILABLE' && isHr && <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.requestResume(conversation.id))}
                    className="min-h-9 rounded-lg border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">申请简历</button>}
                  {conversation.resumeStatus === 'AVAILABLE' && !isHr && <button type="button" disabled={busy} onClick={() => setResumePicker({ conversationId: conversation.id, responding: false })}
                    className="min-h-9 rounded-lg border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">发送简历</button>}
                  {conversation.resumeStatus === 'PENDING' && conversation.resumeRequestedBy === account?.id && <span className="text-xs text-slate-500">等待求职者确认简历申请</span>}
                  {conversation.resumeStatus === 'PENDING' && !isHr && <>
                    <button type="button" disabled={busy} onClick={() => setResumePicker({ conversationId: conversation.id, responding: true })} className="min-h-9 rounded-lg bg-primary-600 px-3 text-sm font-semibold text-white disabled:opacity-50">同意分享简历</button>
                    <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.respondResume(conversation.id, { accepted: false }))} className="min-h-9 rounded-lg px-2 text-sm text-slate-600 hover:bg-slate-100 dark:text-slate-300 dark:hover:bg-slate-800">暂不分享</button>
                  </>}
                  {conversation.resumeStatus === 'SHARED' && isHr && <button type="button" disabled={busy} onClick={() => void downloadResume()}
                    className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm font-medium text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800"><Download className="size-[0.9375rem]" />下载简历</button>}
                </>}
                {conversation.status === 'ACTIVE' && <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.markNotInterested(conversation.id))}
                  className="min-h-9 rounded-lg px-3 text-sm text-rose-700 hover:bg-rose-50 disabled:opacity-50 dark:text-rose-300 dark:hover:bg-rose-950">不感兴趣</button>}
              </div>
            </header>

            {conversation.actionsUnlocked && conversation.contacts && peerContact && <div className="flex flex-wrap items-center gap-x-5 gap-y-2 border-b border-slate-100 bg-slate-50 px-4 py-3 text-sm dark:border-slate-800 dark:bg-slate-950/40 sm:px-5">
              <span className="font-medium text-slate-700 dark:text-slate-200">已交换联系方式</span>
              {peerContact.phone && <span className="text-slate-600 dark:text-slate-300">手机 {peerContact.phone}</span>}
              {peerContact.wechat && <span className="text-slate-600 dark:text-slate-300">微信 {peerContact.wechat}</span>}
            </div>}
            {conversation.actionMessage && <div className={`border-b px-4 py-3 text-sm sm:px-5 ${conversation.status === 'DECLINED_PENDING' ? 'border-rose-200 bg-rose-50 text-rose-800 dark:border-rose-900 dark:bg-rose-950/50 dark:text-rose-200' : 'border-slate-200 bg-slate-50 text-slate-600 dark:border-slate-700 dark:bg-slate-950/40 dark:text-slate-300'}`}>
              <div className="flex flex-wrap items-center justify-between gap-3">
                <span>{conversation.actionMessage}</span>
                {conversation.status === 'DECLINED_PENDING' && conversation.actionMessage.includes('请确认') && <button type="button" disabled={busy} onClick={() => void runAction(() => hireuCommunicationApi.confirmClose(conversation.id))} className="min-h-9 rounded-lg bg-rose-700 px-3 text-sm font-semibold text-white disabled:opacity-50">确认结束沟通</button>}
              </div>
            </div>}

            {!conversation.actionsUnlocked && conversation.status === 'ACTIVE' && <div className="border-b border-slate-100 px-4 py-2.5 text-xs text-slate-500 dark:border-slate-800 sm:px-5">双方互相回复后，可交换联系方式或发送简历文件。</div>}

            <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-5 sm:px-6" aria-label="消息记录">
              {conversation.messages.map(message => eventTypes.has(message.messageType)
                ? <p key={message.id} className="mx-auto max-w-[90%] rounded-full bg-slate-100 px-4 py-2 text-center text-xs text-slate-500 [overflow-wrap:anywhere] dark:bg-slate-800 dark:text-slate-400">{message.content}</p>
                : <div key={message.id} className={`flex ${myMessage(message) ? 'justify-end' : 'justify-start'}`}>
                  {!myMessage(message) && <span className="mr-2 mt-1 grid size-8 shrink-0 place-items-center rounded-full bg-teal-600 text-xs font-semibold text-white">{conversation.counterpartNickname.slice(0, 1)}</span>}
                  <div className={`max-w-[min(82%,38.75rem)] rounded-2xl px-4 py-3 text-sm leading-6 ${myMessage(message) ? 'rounded-br-md bg-primary-600 text-white' : 'rounded-bl-md bg-slate-100 text-slate-800 dark:bg-slate-800 dark:text-slate-100'}`}>
                    <p className="whitespace-pre-wrap break-words">{message.content}</p>
                    <time className={`mt-1 block text-right text-[0.6875rem] ${myMessage(message) ? 'text-primary-100' : 'text-slate-400'}`}>{new Date(message.createdAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}</time>
                  </div>
                </div>)}
            </div>

            <form onSubmit={event => void sendMessage(event)} className="border-t border-slate-200 p-3 dark:border-slate-700 sm:p-4">
              {conversation.status === 'ACTIVE' ? <div className="flex items-end gap-2">
                <textarea aria-label="输入消息" rows={1} maxLength={4000} value={draft} onChange={event => setDraft(event.target.value)}
                  onKeyDown={event => {
                    if (event.nativeEvent.isComposing || event.keyCode === 229) return;
                    if (event.key === 'Enter' && !event.shiftKey) {
                      event.preventDefault();
                      event.currentTarget.form?.requestSubmit();
                    }
                  }}
                  disabled={!conversation.canSendMessage || busy} placeholder={conversation.canSendMessage ? '输入消息，Enter 发送' : '等待对方回复后再发送'}
                  className="dark-input max-h-32 min-h-11 min-w-0 flex-1 resize-y rounded-lg px-3 py-2.5 disabled:cursor-not-allowed disabled:bg-slate-100 dark:disabled:bg-slate-800" />
                <button type="submit" disabled={!conversation.canSendMessage || busy || !draft.trim()}
                  aria-label="发送消息" className="grid size-11 shrink-0 place-items-center rounded-lg bg-primary-600 text-white hover:bg-primary-700 disabled:cursor-not-allowed disabled:opacity-50"><Send className="size-[1.0625rem]" /></button>
              </div> : <p className="px-2 py-2 text-sm text-slate-500">该沟通已结束，消息仅供查看。</p>}
            </form>
          </>}
      </main>
    </div>

    {resumePicker && resumePicker.conversationId === id && (
      <ResumeFilePicker busy={busy} onClose={() => setResumePicker(null)}
        onSend={(resumeId, showError) => runAction(() => resumePicker.responding
          ? hireuCommunicationApi.respondResume(resumePicker.conversationId, { accepted: true, resumeId })
          : hireuCommunicationApi.shareResume(resumePicker.conversationId, resumeId), showError)} />
    )}

    <Modal open={profileOpen} title={isHr ? '求职者在线简历' : '岗位信息'} onClose={() => setProfileOpen(false)} widthClass="max-w-3xl">
      {isHr && conversation?.counterpartResume ? <div className="grid min-w-0 grid-cols-1 max-h-[70vh] gap-5 overflow-y-auto pr-1 [overflow-wrap:anywhere]">
        <div><h3 className="text-lg font-semibold text-slate-900 dark:text-slate-50">{conversation.counterpartResume.fullName || conversation.counterpartResume.nickname}</h3>
          <p className="mt-1 text-sm text-slate-500">{conversation.counterpartResume.gender ? resumeGenderLabels[conversation.counterpartResume.gender] : ''}{conversation.counterpartResume.age ? ` · ${conversation.counterpartResume.age}岁` : ''}</p></div>
        <section><h4 className="text-sm font-semibold">求职意向</h4><p className="mt-2 text-sm text-slate-600 dark:text-slate-300">{conversation.counterpartResume.jobIntentions.join(' · ')}</p></section>
        <section><h4 className="text-sm font-semibold">技能标签</h4><p className="mt-2 text-sm text-slate-600 dark:text-slate-300">{conversation.counterpartResume.skillTags.join(' · ') || '暂未填写'}</p></section>
        <section><h4 className="text-sm font-semibold">工作经历</h4><div className="mt-2 grid gap-3">{conversation.counterpartResume.workExperiences.map((item, index) => <div key={index} className="border-l-2 border-slate-200 pl-3 dark:border-slate-700"><p className="font-medium">{item.position} · {item.company}</p><p className="mt-1 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p></div>)}</div></section>
        <section><h4 className="text-sm font-semibold">项目经历</h4><div className="mt-2 grid gap-3">{conversation.counterpartResume.projectExperiences.map((item, index) => <div key={index} className="border-l-2 border-slate-200 pl-3 dark:border-slate-700"><p className="font-medium">{item.name}</p><p className="mt-1 whitespace-pre-wrap text-sm leading-6 text-slate-600 dark:text-slate-300">{item.description}</p></div>)}</div></section>
        <section><h4 className="text-sm font-semibold">教育经历</h4><div className="mt-2 grid gap-2">{conversation.counterpartResume.educationExperiences.map((item, index) => <p key={index} className="text-sm text-slate-600 dark:text-slate-300">{[item.school, item.major, item.degree].filter(Boolean).join(' · ')}</p>)}</div></section>
      </div> : !isHr && conversation?.job ? <div className="grid max-h-[70vh] gap-4 overflow-y-auto pr-1">
        <div><h3 className="text-lg font-semibold text-slate-900 dark:text-slate-50">{conversation.job.title}</h3><p className="mt-1 font-semibold text-rose-600">{formatMonthlySalary(conversation.job)}</p></div>
        <p className="text-sm text-slate-600 dark:text-slate-300">{employmentTypeLabels[conversation.job.employmentType]} · {conversation.job.city} · {experienceLevelLabels[conversation.job.experienceLevel]} · {educationLevelLabels[conversation.job.educationLevel]}</p>
        <p className="whitespace-pre-wrap text-sm leading-7 text-slate-700 dark:text-slate-300">{conversation.job.description}</p>
      </div> : <p className="text-sm text-slate-500">当前没有可查看的信息。</p>}
    </Modal>
  </section>;
}
