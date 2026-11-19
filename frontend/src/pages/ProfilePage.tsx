import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Camera, KeyRound, Save, Trash2, UserRound } from 'lucide-react';
import { profileApi, type Profile } from '../api/profile';
import { getErrorMessage } from '../api/request';
import { useAuth } from '../auth/AuthContext';

export default function ProfilePage() {
  const { refreshSession } = useAuth();
  const picker = useRef<HTMLInputElement>(null);
  const [profile, setProfile] = useState<Profile | null>(null);
  const [username, setUsername] = useState('');
  const [nickname, setNickname] = useState('');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  useEffect(() => {
    let active = true;
    void profileApi.get().then(value => {
      if (!active) return;
      setProfile(value);
      setUsername(value.username);
      setNickname(value.nickname);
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
      const updated = await profileApi.update({ username: username.trim(), nickname: nickname.trim() });
      setProfile(updated);
      await refreshSession();
      setNotice('个人资料已保存');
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
      <p className="mt-2 text-sm text-slate-600 dark:text-slate-300">维护公开展示资料和登录凭据。</p>

      {error && <p className="mt-5 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
      {notice && <p className="mt-5 rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}

      <section className="mt-6">
        <h2 className="text-base font-semibold text-slate-900 dark:text-slate-50">资料与头像</h2>
        <p className="mt-1 text-sm text-slate-500 dark:text-slate-400">维护公开展示信息，并保持头像与昵称一致。</p>
        <div className="mt-4 grid gap-4 md:grid-cols-2">
          <section className="rounded-xl border border-slate-200 bg-white p-5 shadow-sm dark:border-slate-700 dark:bg-slate-900">
            <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">资料头像</h3>
            <div className="mt-4 flex items-center gap-4">
              <div className="grid size-16 shrink-0 place-items-center overflow-hidden rounded-full bg-teal-600 text-2xl font-semibold text-white">
                {profile.avatarUrl
                  ? <img className="size-full object-cover" src={profile.avatarUrl} alt="当前头像" />
                  : (profile.nickname.slice(0, 1) || <UserRound size={26} aria-hidden="true" />)}
              </div>
              <div className="min-w-0">
                <p className="truncate text-sm font-medium text-slate-800 dark:text-slate-100">{profile.nickname}</p>
                <p className="mt-1 text-xs text-slate-500 dark:text-slate-400">PNG、JPG 或 WebP，最大 5 MB</p>
              </div>
            </div>
            <input ref={picker} className="sr-only" type="file" accept="image/png,image/jpeg,image/webp"
              onChange={event => void changeAvatar(event.currentTarget.files?.[0])} />
            <div className="mt-5 flex flex-wrap gap-2">
              <button type="button" className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm text-slate-700 shadow-sm hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800"
                disabled={busy} onClick={() => picker.current?.click()}>
                <Camera size={15} aria-hidden="true" /> 上传图片
              </button>
              {profile.avatarUrl && <button type="button" disabled={busy} onClick={() => void removeAvatar()}
                className="inline-flex min-h-9 items-center gap-2 rounded-lg border border-slate-200 px-3 text-sm text-slate-700 shadow-sm hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-800">
                <Trash2 size={15} aria-hidden="true" /> 删除
              </button>}
            </div>
          </section>

          <form className="grid content-start gap-4 rounded-xl border border-slate-200 bg-white p-5 shadow-sm dark:border-slate-700 dark:bg-slate-900"
            onSubmit={event => void saveProfile(event)}>
            <h3 className="text-sm font-semibold text-slate-900 dark:text-slate-50">编辑个人资料</h3>
            <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">账号
              <input className="dark-input min-h-10 rounded-lg px-3" required minLength={3} maxLength={32}
                pattern="[A-Za-z0-9_]{3,32}" placeholder="输入账号" value={username}
                onChange={event => setUsername(event.target.value)} />
            </label>
            <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">昵称
              <input className="dark-input min-h-10 rounded-lg px-3" required maxLength={64} placeholder="输入昵称"
                value={nickname} onChange={event => setNickname(event.target.value)} />
            </label>
            <div className="flex justify-end">
              <button className="inline-flex min-h-9 items-center gap-2 rounded-lg bg-primary-600 px-3 text-sm font-semibold text-white shadow-sm hover:bg-primary-700 disabled:opacity-50"
                disabled={busy} type="submit"><Save size={15} aria-hidden="true" /> 保存资料</button>
            </div>
          </form>
        </div>
      </section>

      <form className="mt-5 overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm dark:border-slate-700 dark:bg-slate-900"
        onSubmit={event => void changePassword(event)}>
        <div className="border-b border-slate-200 px-5 py-4 dark:border-slate-700">
          <h2 className="flex items-center gap-2 text-sm font-semibold text-slate-900 dark:text-slate-50"><KeyRound size={16} /> 修改密码</h2>
        </div>
        <div className="grid gap-4 p-5">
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
              disabled={busy} type="submit"><KeyRound size={15} aria-hidden="true" /> 修改密码</button>
          </div>
        </div>
      </form>
    </section>
  );
}
