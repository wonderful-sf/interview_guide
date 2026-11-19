import { useState, type FormEvent } from 'react';
import { ArrowLeft, ArrowRight, BriefcaseBusiness, Eye, EyeOff, ShieldCheck, UserRound, Workflow } from 'lucide-react';
import { Link, Navigate, useSearchParams } from 'react-router-dom';
import { authApi, type Role } from '../api/auth';
import { getErrorMessage } from '../api/request';
import { ROLE_HOME, ROLE_NAMES, useAuth } from '../auth/AuthContext';
import './AuthPage.css';

const ROLES = [
  { role: 'HR', Icon: BriefcaseBusiness, copy: '招聘工作台' },
  { role: 'CANDIDATE', Icon: UserRound, copy: '简历与面试' },
  { role: 'ADMIN', Icon: ShieldCheck, copy: '平台工作台' },
] as const;

export default function AuthPage({ registering = false }: { registering?: boolean }) {
  const { session, loading, login } = useAuth();
  const [params] = useSearchParams();
  const [role, setRole] = useState<Role>(params.get('role') === 'HR' ? 'HR' : 'CANDIDATE');
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [visible, setVisible] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [registered, setRegistered] = useState(false);
  if (session?.account) return <Navigate replace to={ROLE_HOME[session.account.role]} />;

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending || loading) return;
    const input = { username: username.trim(), password, role };
    setError('');
    setPending(true);
    try {
      if (registering) {
        await authApi.register(input);
        setRegistered(true);
        setPassword('');
      } else {
        await login(input);
      }
    } catch (cause) {
      setError(getErrorMessage(cause));
    } finally {
      setPending(false);
    }
  }

  return (
    <main className="hireu-access" id="main-content">
      <a className="hireu-skip" href="#hireu-form">跳至表单</a>
      <section className="hireu-intro" aria-label="HireU 平台">
        <div className="hireu-brand" aria-label="HireU"><span><Workflow size={22} aria-hidden="true" /></span>HireU</div>
        <div className="hireu-intro-body" data-enter>
          <p className="hireu-kicker"><span /> 招聘与面试平台</p>
          <p className="hireu-intro-title">三种身份。<br />各自的工作台。</p>
          <div className="hireu-role-map" data-moment="type" aria-hidden="true">
            {ROLES.map(({ role: item, Icon, copy }, index) => <div className="hireu-map-row" key={item}>
              <Icon size={18} /><strong>{ROLE_NAMES[item]}</strong><span>{copy}</span><small>0{index + 1}</small>
            </div>)}
          </div>
        </div>
        <span className="hireu-intro-foot">HIREU / ACCOUNT ACCESS</span>
      </section>
      <section className="hireu-access-body" aria-labelledby="hireu-form">
        <div className="hireu-form-shell" data-enter>
          <p className="hireu-kicker hireu-form-label">账号入口</p>
          <h1 id="hireu-form" tabIndex={-1}>{registered ? '账号已创建' : registering ? '创建账号' : '登录 HireU'}</h1>
          {registered ? <>
            <p className="hireu-description" role="status">你已注册为{ROLE_NAMES[role]}。返回首页后，使用同一身份登录。</p>
            <Link className="hireu-submit" to={`/?role=${role}`}>返回登录 <ArrowRight size={18} /></Link>
          </> : <>
            <p className="hireu-description">{registering ? '注册为 HR 或求职者。平台管理员由部署人员创建。' : '选择与你的账号匹配的身份。'}</p>
            <form onSubmit={submit}>
              <fieldset className="hireu-roles" disabled={pending}>
                <legend>{registering ? '注册身份' : '登录身份'}</legend>
                <div className="hireu-role-grid">
                  {ROLES.filter(item => !registering || item.role !== 'ADMIN').map(({ role: item, Icon }) => (
                    <label className="hireu-role-choice" key={item}>
                      <input type="radio" name="role" checked={role === item} onChange={() => { setRole(item); setError(''); }} />
                      <span><Icon size={17} aria-hidden="true" />{ROLE_NAMES[item]}</span>
                    </label>
                  ))}
                </div>
              </fieldset>
              <label className="hireu-field">账号
                <input autoComplete="username" name="username" required maxLength={32} disabled={pending}
                  placeholder="字母、数字或下划线" value={username} onChange={event => setUsername(event.target.value)} />
              </label>
              <div className="hireu-field">
                <label htmlFor="hireu-password">密码</label>
                <div className="hireu-password">
                  <input id="hireu-password" name="password" required maxLength={72} minLength={registering ? 12 : undefined}
                    type={visible ? 'text' : 'password'} disabled={pending}
                    autoComplete={registering ? 'new-password' : 'current-password'} value={password}
                    placeholder={registering ? '至少 12 位' : '输入密码'} onChange={event => setPassword(event.target.value)} />
                  <button type="button" aria-label={visible ? '隐藏密码' : '显示密码'} onClick={() => setVisible(!visible)}>
                    {visible ? <EyeOff size={19} /> : <Eye size={19} />}
                  </button>
                </div>
              </div>
              {error && <p className="hireu-form-error" role="alert">{error}</p>}
              <button className="hireu-submit" disabled={pending || loading} type="submit">
                {loading ? '正在检查会话…' : pending ? '正在提交…' : registering ? '注册 HireU' : '登录 HireU'}
                <ArrowRight size={18} aria-hidden="true" />
              </button>
            </form>
            <div className="hireu-form-footer">
              {registering ? <Link to={`/?role=${role}`}><ArrowLeft size={16} /> 返回登录</Link>
                : <>还没有账号？ <Link to={`/register?role=${role === 'HR' ? 'HR' : 'CANDIDATE'}`}>注册账号</Link></>}
            </div>
          </>}
        </div>
      </section>
    </main>
  );
}
