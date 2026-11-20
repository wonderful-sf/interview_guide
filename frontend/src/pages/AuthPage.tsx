import { useState, type FormEvent } from 'react';
import { ArrowLeft, ArrowRight, BriefcaseBusiness, Eye, EyeOff, MessageCircle, ShieldCheck, UserRound } from 'lucide-react';
import { Link, Navigate, useSearchParams } from 'react-router-dom';
import { authApi, type Role } from '../api/auth';
import { getErrorMessage } from '../api/request';
import { ROLE_HOME, ROLE_NAMES, useAuth } from '../auth/AuthContext';
import './AuthPage.css';

const ROLES = [
  { role: 'HR', Icon: BriefcaseBusiness },
  { role: 'CANDIDATE', Icon: UserRound },
  { role: 'ADMIN', Icon: ShieldCheck },
] as const;
const FEATURES = [
  { title: '任选', Icon: BriefcaseBusiness, copy: '各大行业职位任选' },
  { title: '沟通', Icon: MessageCircle, copy: '各种职位及时沟通' },
];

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
      <section className="hireu-stage hero" aria-labelledby="hireu-form" data-enter>
        <a className="hireu-skip skip-link" href="#hireu-form">跳至表单</a>
        <div className="hireu-access-card dark-card app-frame">
          <aside className="hireu-intro" aria-label="HireU 平台介绍">
            <div className="hireu-brand">
              <img className="hireu-brand-mark" src="/favicon.svg" alt="" />
              <div><strong>HireU</strong><p>招聘平台</p></div>
            </div>
            <ul className="hireu-features" aria-label="平台特色">
              {FEATURES.map(({ title, Icon, copy }) => <li className="hireu-feature" key={title}>
                <span className="hireu-feature-icon"><Icon className="size-[1.125rem]" aria-hidden="true" /></span>
                <div><strong>{title}</strong><span>{copy}</span></div>
              </li>)}
            </ul>
            <svg className="hireu-skyline" aria-hidden="true" viewBox="0 0 320 160" preserveAspectRatio="xMidYMax slice" fill="none">
              <g stroke="currentColor" strokeWidth="1.15" strokeLinejoin="round">
                <path d="M0 146h320M0 118h46v28m-35-18h24m-24 9h24M57 146V76h56v70M53 76h64m-49-9h34v9M68 89h34M68 102h34m-34 13h34m-34 13h34M79 76v70m13-70v70" />
                <path d="M124 146v-29h39v29m-32-19h25m-25 9h25M173 146V66l51-24v104m-51-80h51m-42 14h33m-33 14h33m-33 14h33m-33 14h33m-26-56v80m12-80v80m11-80v80" />
                <path d="M234 146c4-20 14-34 28-44 14 10 24 24 28 44m-46-21h36m-40 10h44M299 146v-54h21m-21 13h21m-21 13h21m-21 13h21M17 58h27m-19-7h16M248 73h30m-17-7h25" />
              </g>
            </svg>
          </aside>
          <div className="hireu-access-body">
            <div className="hireu-form-shell">
              <h1 id="hireu-form" tabIndex={-1}>{registered ? '账号已创建' : registering ? '创建账号' : '登录 HireU'}</h1>
              {registered ? <>
                <p className="hireu-description" role="status">你已注册为{ROLE_NAMES[role]}。返回首页后，使用同一身份登录。</p>
                <Link className="hireu-submit btn-primary" to={`/?role=${role}`}>返回登录 <ArrowRight className="size-[1.125rem]" /></Link>
              </> : <>
                {registering && <p className="hireu-description">注册为 HR 或求职者。平台管理员由部署人员创建。</p>}
                <form onSubmit={submit} aria-busy={pending || loading}>
                  <fieldset className="hireu-roles" disabled={pending}>
                    <legend>{registering ? '注册身份' : '登录身份'}</legend>
                    <div className="hireu-role-grid">
                      {ROLES.filter(({ role: item }) => !registering || item !== 'ADMIN').map(({ role: item, Icon }) => (
                        <label className="hireu-role-choice" key={item}>
                          <input type="radio" name="role" checked={role === item} onChange={() => { setRole(item); setError(''); }} />
                          <span><Icon className="size-[1rem]" aria-hidden="true" />{ROLE_NAMES[item]}</span>
                        </label>
                      ))}
                    </div>
                  </fieldset>
                  <label className="hireu-field">账号
                    <input className="dark-input" autoComplete="username" name="username" required maxLength={32} disabled={pending}
                      placeholder={registering ? '字母、数字或下划线' : '输入账号'} value={username} onChange={event => setUsername(event.target.value)} />
                  </label>
                  <div className="hireu-field">
                    <label htmlFor="hireu-password">密码</label>
                    <div className="hireu-password">
                      <input className="dark-input" id="hireu-password" name="password" required maxLength={72} minLength={registering ? 6 : undefined}
                        type={visible ? 'text' : 'password'} disabled={pending}
                        autoComplete={registering ? 'new-password' : 'current-password'} value={password}
                        placeholder={registering ? '至少 6 位' : '输入密码'} onChange={event => setPassword(event.target.value)} />
                      <button type="button" aria-label={visible ? '隐藏密码' : '显示密码'} onClick={() => setVisible(!visible)}>
                        {visible ? <EyeOff className="size-[1.1875rem]" /> : <Eye className="size-[1.1875rem]" />}
                      </button>
                    </div>
                  </div>
                  {error && <p className="hireu-form-error" role="alert">{error}</p>}
                  <button className="hireu-submit btn-primary" disabled={pending || loading} type="submit">
                    {loading ? '正在检查会话…' : pending ? '正在提交…' : registering ? '注册 HireU' : '登录 HireU'}
                    <ArrowRight className="size-[1.125rem]" aria-hidden="true" />
                  </button>
                </form>
                <div className="hireu-form-footer">
                  {registering ? <Link to={`/?role=${role}`}><ArrowLeft className="size-[1rem]" /> 返回登录</Link>
                    : <>还没有账号？ <Link to={`/register?role=${role === 'HR' ? 'HR' : 'CANDIDATE'}`}>注册账号</Link></>}
                </div>
              </>}
            </div>
          </div>
        </div>
      </section>
    </main>
  );
}
