import { useEffect, useMemo, useState, type FormEvent } from 'react';
import { Plus, ShieldCheck, Trash2 } from 'lucide-react';
import { adminAccountsApi, type ManagedAccount } from '../api/adminAccounts';
import { getErrorMessage } from '../api/request';
import ConfirmDialog from '../components/ConfirmDialog';
import Modal from '../components/Modal';
import StatusBadge from '../components/hireu/StatusBadge';
import { ROLE_NAMES, useAuth } from '../auth/AuthContext';

export default function AdminAccountsPage() {
  const { session } = useAuth();
  const [accounts, setAccounts] = useState<ManagedAccount[]>([]);
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [query, setQuery] = useState('');
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [creating, setCreating] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [pendingDelete, setPendingDelete] = useState<ManagedAccount | null>(null);
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');

  async function loadAccounts() {
    setLoading(true);
    try {
      setAccounts(await adminAccountsApi.list());
      setError('');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => { void loadAccounts(); }, []);

  const filtered = useMemo(() => {
    const needle = query.trim().toLowerCase();
    return needle ? accounts.filter(account =>
      account.username.toLowerCase().includes(needle) || account.nickname.toLowerCase().includes(needle)) : accounts;
  }, [accounts, query]);

  async function createAdmin(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setCreating(true);
    setFormError('');
    setNotice('');
    try {
      const account = await adminAccountsApi.create(username.trim(), password);
      setAccounts(current => [account, ...current]);
      setUsername('');
      setPassword('');
      setCreateOpen(false);
      setNotice('管理员账号已创建');
    } catch (reason) {
      setFormError(getErrorMessage(reason));
    } finally {
      setCreating(false);
    }
  }

  async function toggleAccount(account: ManagedAccount) {
    if (busyId !== null) return;
    setBusyId(account.id);
    setError('');
    setNotice('');
    try {
      const updated = await adminAccountsApi.setEnabled(account.id, !account.enabled);
      setAccounts(current => current.map(item => item.id === updated.id ? updated : item));
      setNotice(updated.enabled ? '账号已启用' : '账号已停用');
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setBusyId(null);
    }
  }

  async function deleteAccount() {
    if (!pendingDelete) return;
    setDeleting(true);
    setError('');
    try {
      await adminAccountsApi.delete(pendingDelete.id);
      setAccounts(current => current.filter(account => account.id !== pendingDelete.id));
      setNotice('账号已删除');
      setPendingDelete(null);
    } catch (reason) {
      setError(getErrorMessage(reason));
    } finally {
      setDeleting(false);
    }
  }

  return (
    <section className="mx-auto max-w-5xl px-3 py-8 sm:px-2">
      <div className="flex flex-wrap items-center justify-between gap-4 border-b border-slate-200 pb-5 dark:border-slate-700">
        <div>
          <h1 className="text-2xl font-semibold text-slate-900 dark:text-slate-50">账号管理</h1>
          <p className="mt-2 text-sm text-slate-600 dark:text-slate-300">创建管理员账号并管理平台账号状态。</p>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <span className="inline-flex items-center gap-2 text-sm text-slate-500"><ShieldCheck className="size-[1.0625rem]" aria-hidden="true" />平台管理员</span>
          <button type="button" onClick={() => { setFormError(''); setCreateOpen(true); }}
            className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700">
            <Plus className="size-[1.0625rem]" aria-hidden="true" />创建管理员
          </button>
        </div>
      </div>

      {error && <p className="mt-5 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700 dark:bg-red-950 dark:text-red-200" role="alert">{error}</p>}
      {notice && <p className="mt-5 rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200" role="status">{notice}</p>}

      <div className="my-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-100 bg-white p-4 shadow-sm dark:border-slate-700 dark:bg-slate-800">
        <h2 className="font-semibold text-slate-900 dark:text-slate-50">平台账号 <span className="font-normal text-slate-500">{accounts.length}</span></h2>
        <input aria-label="搜索账号" className="dark-input min-h-10 w-full max-w-xs rounded-lg px-3" placeholder="搜索账号或昵称"
          value={query} onChange={event => setQuery(event.target.value)} />
      </div>

      {loading ? <p className="py-8 text-sm text-slate-500">正在加载账号…</p> : filtered.length === 0 ?
        <p className="py-8 text-sm text-slate-500">没有匹配的账号。</p> :
        <div className="grid gap-3">
          {filtered.map(account => {
            const isSelf = account.id === session?.account?.id;
            return (
              <article key={account.id} className="grid min-w-0 gap-4 rounded-xl border border-slate-100 bg-white p-4 shadow-sm sm:grid-cols-[minmax(0,1fr)_auto] sm:items-center sm:p-5 dark:border-slate-700 dark:bg-slate-800">
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
                    <h3 className="font-semibold text-slate-900 dark:text-slate-50">{account.nickname}</h3>
                    <span className="text-sm text-slate-500">{account.username}</span>
                    <span className="rounded-full bg-slate-100 px-2 py-1 text-xs text-slate-600 dark:bg-slate-700 dark:text-slate-200">{ROLE_NAMES[account.role]}</span>
                    {isSelf && <span className="text-xs font-medium text-primary-700 dark:text-primary-300">当前账号</span>}
                  </div>
                  <p className="mt-2 text-xs text-slate-500">{new Date(account.createdAt).toLocaleDateString()} 创建</p>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <StatusBadge active={account.enabled}>{account.enabled ? '已启用' : '已停用'}</StatusBadge>
                  <button type="button" disabled={busyId !== null || (isSelf && account.enabled)}
                    title={isSelf && account.enabled ? '不能停用当前管理员账号' : undefined}
                    onClick={() => void toggleAccount(account)}
                    className={`min-h-10 rounded-lg border px-3 text-sm font-medium disabled:cursor-not-allowed disabled:opacity-50 ${account.enabled
                      ? 'border-red-200 text-red-700 hover:bg-red-50 dark:border-red-900 dark:text-red-300 dark:hover:bg-red-950'
                      : 'border-emerald-200 text-emerald-800 hover:bg-emerald-50 dark:border-emerald-900 dark:text-emerald-300 dark:hover:bg-emerald-950'}`}>
                    {busyId === account.id ? '正在更新…' : account.enabled ? '停用账号' : '启用账号'}
                  </button>
                  <button type="button" disabled={busyId !== null || deleting || isSelf}
                    title={isSelf ? '不能删除当前管理员账号' : '删除用户'}
                    onClick={() => setPendingDelete(account)}
                    aria-label={`删除用户 ${account.username}`}
                    className="grid size-10 place-items-center rounded-lg border border-red-200 text-red-700 hover:bg-red-50 disabled:cursor-not-allowed disabled:opacity-50 dark:border-red-900 dark:text-red-300 dark:hover:bg-red-950">
                    <Trash2 className="size-[1rem]" aria-hidden="true" />
                  </button>
                </div>
              </article>
            );
          })}
        </div>}

      <Modal open={createOpen} title="创建管理员" onClose={() => setCreateOpen(false)} busy={creating}>
        <form className="grid gap-4" onSubmit={event => void createAdmin(event)}>
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">新管理员账号
            <input className="dark-input min-h-11 rounded-xl px-3" required minLength={3} maxLength={32}
              pattern="[A-Za-z0-9_]{3,32}" value={username} onChange={event => setUsername(event.target.value)} />
          </label>
          <label className="grid gap-2 text-sm font-medium text-slate-700 dark:text-slate-200">初始密码
            <input className="dark-input min-h-11 rounded-xl px-3" required minLength={6} maxLength={72} type="password"
              autoComplete="new-password" value={password} onChange={event => setPassword(event.target.value)} />
          </label>
          {formError && <p className="text-sm text-red-700 dark:text-red-300" role="alert">{formError}</p>}
          <div className="flex flex-wrap justify-end gap-2 pt-2">
            <button type="button" disabled={creating} onClick={() => setCreateOpen(false)}
              className="min-h-10 rounded-xl border border-slate-300 px-4 text-sm text-slate-700 hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700">取消</button>
            <button type="submit" disabled={creating}
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50">
              <Plus className="size-[1rem]" aria-hidden="true" />{creating ? '正在创建…' : '创建管理员'}
            </button>
          </div>
        </form>
      </Modal>

      <ConfirmDialog
        open={pendingDelete !== null}
        title="删除用户"
        message={pendingDelete?.role === 'HR'
          ? `确定删除 HR 账号“${pendingDelete.username}”吗？该 HR 发布的岗位也会一并删除，此操作无法恢复。`
          : `确定删除用户“${pendingDelete?.nickname ?? ''}”吗？此操作无法恢复。`}
        confirmText="确定删除"
        confirmVariant="danger"
        loading={deleting}
        onCancel={() => setPendingDelete(null)}
        onConfirm={() => void deleteAccount()}
      />
    </section>
  );
}
