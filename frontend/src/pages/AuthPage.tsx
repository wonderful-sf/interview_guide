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
      <svg className="hireu-skyline" aria-hidden="true" viewBox="0 0 1440 320" preserveAspectRatio="xMidYMax slice" fill="none">
        <g stroke="currentColor" strokeWidth="1.25" strokeLinejoin="round">
          <path d="M0 299h1440M0 215h57v84M15 231h28m-28 17h28m-28 17h28M67 299V147h120v152M62 147h130m-109-14h88v14M86 170h82m-82 21h82m-82 21h82m-82 21h82m-82 21h82m-82 21h82M108 147v152m38-152v152" />
          <path d="M206 299v-61h80v61m-65-47h50m-50 18h50m-50 17h50M301 299v-74l107-35v109m-89-62v62m23-70v70m23-78v78m23-86v86m-87-51 107-35m-107 62 107-35M432 299v-44h72v44M443 268h50m-50 16h50" />
          <path d="M535 299v-33h119v33m-102-16h86M675 299v-38l57-17 56 17v38m-113-38h113m-83 9v29m27-29v29m27-29v29M822 299v-53h76v53m-63-39h50m-50 17h50M921 299c6-44 33-82 72-103 39 21 66 59 72 103m-126-34h108m-97-18h86m-70-18h54m-58 54h62m-31-87v103" />
          <path d="M1088 299V194h80v105m-65-90h50m-50 17h50m-50 17h50m-50 17h50m-50 17h50m-25-83v105M1190 299V112l22-24h65v211m-87-187h87m-67 17h49m-49 22h49m-49 22h49m-49 22h49m-49 22h49m-49 22h49m-49 22h49m-49 22h49m-25-171v187" />
          <path d="M1297 299v-60h64v60m-51-47h37m-37 17h37m-37 17h37M1376 299V193h64m-47 21h47m-47 20h47m-47 20h47m-47 20h47M122 93h90m-69-11h48m1154 41h58m-71 11h83" />
        </g>
      </svg>
      <div className="hireu-access-card" data-enter>
        <aside className="hireu-intro" aria-label="HireU 工作台介绍">
          <div className="hireu-brand">
            <span className="hireu-brand-mark"><Workflow size={22} aria-hidden="true" /></span>
            <div><strong>HireU</strong><p>招聘与面试平台</p></div>
          </div>
          <ul className="hireu-role-map" aria-label="工作台类型" data-moment="type">
            {ROLES.map(({ role: item, Icon, copy }) => <li className="hireu-map-row" key={item}>
              <Icon size={19} aria-hidden="true" />
              <div><strong>{ROLE_NAMES[item]}</strong><span>{copy}</span></div>
            </li>)}
          </ul>
        </aside>
        <section className="hireu-access-body" aria-labelledby="hireu-form">
          <div className="hireu-form-shell">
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
                    {ROLES.filter(item => !registering || item.role !== 'ADMIN').map(({ role: item }) => (
                      <label className="hireu-role-choice" key={item}>
                        <input type="radio" name="role" checked={role === item} onChange={() => { setRole(item); setError(''); }} />
                        <span>{ROLE_NAMES[item]}</span>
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
      </div>
    </main>
  );
}
