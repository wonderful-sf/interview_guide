import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Camera, ChevronRight, FileText, KeyRound, Save, Trash2, UserRound } from 'lucide-react';
import { profileApi, type Profile } from '../api/profile';
import OnlineResumeEditor from '../components/hireu/OnlineResumeEditor';
import Modal from '../components/Modal';
import { getErrorMessage } from '../api/request';
import { useAuth } from '../auth/AuthContext';

export default function ProfilePage() {
  const { refreshSession } = useAuth();
  const picker = useRef<HTMLInputElement>(null);
  const [profile, setProfile] = useState<Profile | null>(null);
  const [username, setUsername] = useState('');
  const [nickname, setNickname] = useState('');
  const [phone, setPhone] = useState('');
  const [wechat, setWechat] = useState('');
  const [greetingMessage, setGreetingMessage] = useState('');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [activeModal, setActiveModal] = useState<'profile' | 'resume' | 'password' | null>(null);

  useEffect(() => {
    let active = true;
    void profileApi.get().then(value => {
      if (!active) return;
      setProfile(value);
      setUsername(value.username);
      setNickname(value.nickname);
      setPhone(value.phone ?? '');
      setWechat(value.wechat ?? '');
      setGreetingMessage(value.greetingMessage ?? '');
    }).catch(reason => {
      if (active) setError(getErrorMessage(reason));
    });
    return () => { active = false; };
  }, []);

  async function saveProfile(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const updated = await profileApi.update({
        username: username.trim(), nickname: nickname.trim(), phone: phone.trim(),
        wechat: wechat.trim(), greetingMessage: greetingMessage.trim(),
      });
      setProfile(updated);
      setPhone(updated.phone ?? '');
      setWechat(updated.wechat ?? '');
      setGreetingMessage(updated.greetingMessage ?? '');
      await refreshSession();
      setNotice('个人资料已保存');
      setActiveModal(null);
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  async function changeAvatar(file?: File) {
    if (!file) return;
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const updated = await profileApi.uploadAvatar(file);
      setProfile(updated);
      await refreshSession();
      setNotice('头像已更新');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
      if (picker.current) picker.current.value = '';
    }
  }

  async function removeAvatar() {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const updated = await profileApi.deleteAvatar();
      setProfile(updated);
      await refreshSession();
      setNotice('头像已移除');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  async function changePassword(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError('');
    setNotice('');
    if (newPassword !== confirmPassword) {
      setError('两次输入的新密码不一致');
      return;
    }
    setBusy(true);
    try {
      await profileApi.changePassword({ currentPassword, newPassword });
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      await refreshSession();
      window.location.assign('/');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusy(false);
    }
  }

  function openModal(modal: 'profile' | 'resume' | 'password') {
    setError('');
    setNotice('');
    if (modal === 'profile' && profile) {
      setUsername(profile.username);
      setNickname(profile.nickname);
      setPhone(profile.phone ?? '');
      setWechat(profile.wechat ?? '');
      setGreetingMessage(profile.greetingMessage ?? '');
    }
    if (modal === 'password') {
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
    }
    setActiveModal(modal);
  }

  function closeModal() {
    setError('');
    setActiveModal(null);
  }

  if (!profile) {
    return <section className="max-w-3xl px-3 py-8 sm:px-2" aria-busy={!error}>
      <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">个人中心</h1>
      {error ? <p className="mt-4 text-sm text-red-700 dark:text-red-300" role="alert">{error}</p>
        : <p className="mt-4 text-sm text-slate-500">正在加载个人资料…</p>}
    </section>;
  }

  return (
    <section className="mx-auto max-w-3xl px-3 py-8 sm:px-2">
      <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">个人中心</h1>
      <p className="mt-2 text-sm text-slate-600 dark:text-slate-300">管理个人资料、在线简历和登录密码。</p>

      {!activeModal && error && <p className="mt-5 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
      {!activeModal && notice && <p className="mt-5 rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}

      <div className={`mt-6 grid gap-3 ${profile.role === 'CANDIDATE' ? 'md:grid-cols-3' : 'sm:grid-cols-2'}`}>
        <button type="button" aria-haspopup="dialog" aria-expanded={activeModal === 'profile'} onClick={() => openModal('profile')}
          className="group flex min-h-24 min-w-0 items-center gap-3 rounded-xl border border-slate-200 bg-white p-4 text-left shadow-sm transition-colors hover:border-primary-300 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-primary-600 dark:border-slate-700 dark:bg-slate-900 dark:hover:border-primary-700 dark:hover:bg-slate-800">
          <span className="grid size-10 shrink-0 place-items-center rounded-lg bg-primary-50 text-primary-700 dark:bg-primary-950 dark:text-primary-300"><UserRound className="size-[1.1875rem]" aria-hidden="true" /></span>
          <span className="min-w-0 flex-1">
            <span className="block text-sm font-semibold text-slate-900 dark:text-slate-50">个人资料</span>
            <span className="mt-1 block text-xs text-slate-500 dark:text-slate-400">头像、账号、联系方式与招呼语</span>
          </span>
          <ChevronRight className="size-4 shrink-0 text-slate-400 transition-transform group-hover:translate-x-0.5" aria-hidden="true" />
        </button>

        {profile.role === 'CANDIDATE' && <button type="button" aria-haspopup="dialog" aria-expanded={activeModal === 'resume'} onClick={() => openModal('resume')}
          className="group flex min-h-24 min-w-0 items-center gap-3 rounded-xl border border-slate-200 bg-white p-4 text-left shadow-sm transition-colors hover:border-primary-300 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-primary-600 dark:border-slate-700 dark:bg-slate-900 dark:hover:border-primary-700 dark:hover:bg-slate-800">
          <span className="grid size-10 shrink-0 place-items-center rounded-lg bg-primary-50 text-primary-700 dark:bg-primary-950 dark:text-primary-300"><FileText className="size-[1.1875rem]" aria-hidden="true" /></span>
          <span className="min-w-0 flex-1">
            <span className="block text-sm font-semibold text-slate-900 dark:text-slate-50">在线简历</span>
            <span className="mt-1 block text-xs text-slate-500 dark:text-slate-400">求职意向、经历与 PDF</span>
          </span>
          <ChevronRight className="size-4 shrink-0 text-slate-400 transition-transform group-hover:translate-x-0.5" aria-hidden="true" />
        </button>}

        <button type="button" aria-haspopup="dialog" aria-expanded={activeModal === 'password'} onClick={() => openModal('password')}
          className="group flex min-h-24 min-w-0 items-center gap-3 rounded-xl border border-slate-200 bg-white p-4 text-left shadow-sm transition-colors hover:border-primary-300 hover:bg-slate-50 focus-visible:outline focus-visible:outline-2 focus-visible:outline-primary-600 dark:border-slate-700 dark:bg-slate-900 dark:hover:border-primary-700 dark:hover:bg-slate-800">
          <span className="grid size-10 shrink-0 place-items-center rounded-lg bg-primary-50 text-primary-700 dark:bg-primary-950 dark:text-primary-300"><KeyRound className="size-[1.1875rem]" aria-hidden="true" /></span>
          <span className="min-w-0 flex-1">
            <span className="block text-sm font-semibold text-slate-900 dark:text-slate-50">修改密码</span>
            <span className="mt-1 block text-xs text-slate-500 dark:text-slate-400">更新登录凭据</span>
          </span>
          <ChevronRight className="size-4 shrink-0 text-slate-400 transition-transform group-hover:translate-x-0.5" aria-hidden="true" />
        </button>
      </div>

      <Modal open={activeModal === 'profile'} title="个人资料" onClose={closeModal} busy={busy} widthClass="max-w-3xl">
        <div className="flex max-h-[75vh] min-h-0 flex-col">
          {error && <p className="mb-4 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
          {notice && <p className="mb-4 rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}
          <div className="min-h-0 flex-1 overflow-y-auto pr-1">
            <div className="grid min-w-0 gap-6 sm:grid-cols-[minmax(0,11.25rem)_minmax(0,1fr)]">
              <div className="grid content-start gap-4">
                <div className="flex items-center gap-3 sm:flex-col sm:items-start">
                  <div className="grid size-16 shrink-0 place-items-center overflow-hidden rounded-full bg-teal-600 text-2xl font-semibold text-white">
                    {profile.avatarUrl
                      ? <img className="size-full object-cover" src={profile.avatarUrl} alt="当前头像" />
                      : (profile.nickname.slice(0, 1) || <UserRound className="size-[1.625rem]" aria-hidden="true" />)}
                  </div>
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-slate-800 dark:text-slate-100">{profile.nickname}</p>
                    <p className="mt-1 text-xs text-slate-500 dark:text-slate-400">PNG、JPG 或 WebP，最大 5 MB</p>
                  </div>
                </div>
                <input ref={picker} className="sr-only" type="file" accept="image/png,image/jpeg,image/webp"
                  aria-label="选择头像图片" onChange={event => void changeAvatar(event.currentTarget.files?.[0])} />
                <div className="flex flex-wrap gap-2">
                  <button type="button" className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm text-slate-700 shadow-sm hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800"
                    disabled={busy} onClick={() => picker.current?.click()}>
                    <Camera className="size-[0.9375rem]" aria-hidden="true" /> 上传图片
                  </button>
                  {profile.avatarUrl && <button type="button" disabled={busy} onClick={() => void removeAvatar()}
                    className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm text-slate-700 shadow-sm hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">
                    <Trash2 className="size-[0.9375rem]" aria-hidden="true" /> 删除
                  </button>}
                </div>
              </div>

              <form id="personal-profile-form" className="grid min-w-0 content-start gap-4" onSubmit={event => void saveProfile(event)}>
                <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">账号
                  <input className="dark-input min-h-10 rounded-lg px-3" required minLength={3} maxLength={32}
                    pattern="[A-Za-z0-9_]{3,32}" placeholder="输入账号" value={username}
                    onChange={event => setUsername(event.target.value)} />
                </label>
                <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">昵称
                  <input className="dark-input min-h-10 rounded-lg px-3" required maxLength={64} placeholder="输入昵称"
                    value={nickname} onChange={event => setNickname(event.target.value)} />
                </label>
                <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">手机号
                  <input className="dark-input min-h-10 rounded-lg px-3" maxLength={40} autoComplete="tel"
                    value={phone} onChange={event => setPhone(event.target.value)} />
                </label>
                <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">微信号
                  <input className="dark-input min-h-10 rounded-lg px-3" maxLength={80}
                    value={wechat} onChange={event => setWechat(event.target.value)} />
                </label>
                <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">沟通招呼语
                  <textarea className="dark-input min-h-24 resize-y rounded-lg px-3 py-2" maxLength={500}
                    value={greetingMessage} onChange={event => setGreetingMessage(event.target.value)} />
                </label>
                <p className="text-xs text-slate-500 dark:text-slate-400">手机号和微信号不会出现在简历广场，双方同意交换后才会互相展示。</p>
              </form>
            </div>
          </div>
          <div className="flex shrink-0 justify-end border-t border-slate-200 pt-3 dark:border-slate-700">
            <button form="personal-profile-form" className="inline-flex min-h-9 items-center gap-2 rounded-lg bg-primary-600 px-3 text-sm font-semibold text-white shadow-sm hover:bg-primary-700 disabled:opacity-50"
              disabled={busy} type="submit"><Save className="size-[0.9375rem]" aria-hidden="true" /> 保存资料</button>
          </div>
        </div>
      </Modal>

      {profile.role === 'CANDIDATE' && <Modal open={activeModal === 'resume'} title="在线简历" onClose={closeModal} widthClass="max-w-5xl">
        <OnlineResumeEditor />
      </Modal>}

      <Modal open={activeModal === 'password'} title="修改密码" onClose={closeModal} busy={busy}>
        <form className="grid max-h-[75vh] gap-4 overflow-y-auto pr-1" onSubmit={event => void changePassword(event)}>
          {error && <p className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">当前密码
            <input className="dark-input min-h-10 rounded-lg px-3" required maxLength={72} type="password" autoComplete="current-password"
              value={currentPassword} onChange={event => setCurrentPassword(event.target.value)} />
          </label>
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">新密码
            <input className="dark-input min-h-10 rounded-lg px-3" required minLength={6} maxLength={72} type="password" autoComplete="new-password"
              value={newPassword} onChange={event => setNewPassword(event.target.value)} />
            <span className="text-xs font-normal text-slate-500 dark:text-slate-400">密码至少需要 6 个字符</span>
          </label>
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">确认新密码
            <input className="dark-input min-h-10 rounded-lg px-3" required minLength={6} maxLength={72} type="password" autoComplete="new-password"
              value={confirmPassword} onChange={event => setConfirmPassword(event.target.value)} />
          </label>
          <div className="flex justify-end border-t border-slate-100 pt-4 dark:border-slate-800">
            <button className="inline-flex min-h-9 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white shadow-sm hover:bg-primary-700 disabled:opacity-50"
              disabled={busy} type="submit"><KeyRound className="size-[0.9375rem]" aria-hidden="true" /> 修改密码</button>
          </div>
        </form>
      </Modal>
    </section>
  );
}
