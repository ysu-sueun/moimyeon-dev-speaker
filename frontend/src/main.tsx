import { useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, errorMessage } from './api.ts';
import { Field, Form } from './ui.tsx';
import { HostSpace } from './Host.tsx';
import type { Account } from './Host.tsx';
import { InstructorPage, Search, SentList, SentRequest } from './Client.tsx';
import { parseQuery } from './client.ts';
import './styles.css';
import './atelier.css';
import './mvp-theme.css';
import './host.css';
import './client.css';

/** "#/instructors/5?date=…" → 경로 "/instructors/5", 조건 "date=…". */
const currentRoute = () => {
  const hash = location.hash.slice(1) || '/';
  const at = hash.indexOf('?');
  return at < 0 ? { path: hash, search: '' } : { path: hash.slice(0, at) || '/', search: hash.slice(at + 1) };
};

function Login({ onLogin }: { onLogin: (account: Account) => void }) {
  const [signup, setSignup] = useState(false);
  const [notice, setNotice] = useState('');
  async function submit(data: FormData) {
    const email = String(data.get('email'));
    const password = String(data.get('password'));
    if (signup) {
      await api('/auth/signup', { email, password, name: data.get('name'), phone: data.get('phone') });
      setNotice('가입했습니다. 등록한 이메일과 비밀번호로 로그인하세요.');
      setSignup(false);
      return;
    }
    await api('/auth/login', new URLSearchParams({ email, password }));
    onLogin(await api<Account>('/me'));
    location.hash = '/';
  }
  return <>
    <h1>{signup ? '회원가입' : '로그인'}</h1>
    {notice && <p role="status">{notice}</p>}
    <Form key={String(signup)} action={submit} label={signup ? '가입하기' : '로그인'}>
      {signup && <><Field name="name" label="이름" maxLength={50} />
        <Field name="phone" label="휴대전화" type="tel" maxLength={20} /></>}
      <Field name="email" label="이메일" type="email" maxLength={255} />
      <label>비밀번호<input name="password" type="password" required
        autoComplete={signup ? 'new-password' : 'current-password'} minLength={signup ? 8 : undefined} /></label>
    </Form>
    <button className="secondary" onClick={() => { setNotice(''); setSignup(!signup); }}>
      {signup ? '로그인으로 이동' : '회원가입'}
    </button>
  </>;
}

// 7a: 역할 표시를 섭외 서비스 이름으로 바꿨다(USER = 섭외자, HOST = 강사, 결정 011).
function Profile({ account }: { account: Account }) {
  return <>
    <h1>내 정보</h1>
    <p>{account.name} · {account.email}{account.phone ? ` · ${account.phone}` : ''}</p>
    {account.role === 'HOST'
      ? <p>강사 · 섭외 요청도 보낼 수 있습니다. <a href="#/host">강사 공간으로</a></p>
      : <p>섭외자 · 강의를 하신다면 <a href="#/host/profile">강사 프로필을 등록</a>하세요.</p>}
  </>;
}

function Health() {
  const [message, setMessage] = useState('');
  return <><h1>모이면 개발환경</h1><button onClick={async () => {
    try {
      const health = await api<{ status: string }>('/health');
      setMessage(health.status === 'UP' ? '연결 성공 · Spring Boot가 응답했습니다.' : '상태 응답을 확인하세요.');
    } catch (error) { setMessage(errorMessage(error)); }
  }}>API 연결 확인</button><p role="status">{message}</p></>;
}

function App() {
  const [account, setAccount] = useState<Account | null>(null);
  const [ready, setReady] = useState(false);
  const [route, setRoute] = useState(currentRoute);
  const { path, search } = route;
  const [error, setError] = useState('');

  useEffect(() => {
    function navigate() { setRoute(currentRoute()); setError(''); }
    window.addEventListener('hashchange', navigate);
    let active = true;
    api<Account>('/me').then(
      data => { if (active) setAccount(data); },
      issue => {
        if (active && !(issue instanceof ApiError && issue.status === 401)) {
          setError(errorMessage(issue));
        }
      },
    ).finally(() => { if (active) setReady(true); });
    return () => { active = false; window.removeEventListener('hashchange', navigate); };
  }, []);

  useEffect(() => { window.scrollTo(0, 0); }, [path]);
  let page: ReactNode = <p>페이지를 찾을 수 없습니다.</p>;
  if (!ready) page = <p role="status">불러오는 중…</p>;
  else if (path === '/') page = <Search query={parseQuery(search)} />;
  else if (/^\/instructors\/\d+$/.test(path)) page = <InstructorPage key={path} id={Number(path.split('/')[2])} query={parseQuery(search)} account={account} />;
  else if (path === '/requests' && account) page = <SentList status={new URLSearchParams(search).get('status') ?? ''} />;
  else if (/^\/requests\/\d+$/.test(path) && account) page = <SentRequest key={path} id={Number(path.split('/')[2])} />;
  else if (path.startsWith('/requests')) page = <a href="#/login">로그인이 필요합니다.</a>;
  else if (path === '/health') page = <Health />;
  else if (path === '/login') page = account ? <a href="#/profile">내 정보로</a> : <Login onLogin={setAccount} />;
  else if (path === '/profile' && account) page = <Profile account={account} />;
  else if (path === '/profile') page = <a href="#/login">로그인이 필요합니다.</a>;
  else if ((path === '/host' || path.startsWith('/host/')) && account) page = <HostSpace account={account} path={path} onAccount={setAccount} />;
  else if (path === '/host' || path.startsWith('/host/')) page = <a href="#/login">로그인이 필요합니다.</a>;

  async function logout() {
    try {
      await api('/auth/logout', {});
      setAccount(null);
      location.hash = '/';
    } catch (issue) { setError(errorMessage(issue)); }
  }

  return <><div className="atelier-topline">일정을 먼저 확인하는 강사 섭외, 모이면</div><header className="site-header"><a className="brand" href="#/">모이면</a>
    <nav aria-label="주 메뉴">
      <a href="#/" aria-current={path === '/' ? 'page' : undefined}>강사 찾기</a>
      {account && <a href="#/requests" aria-current={path.startsWith('/requests') ? 'page' : undefined}>보낸 요청</a>}
      {account?.role === 'HOST' && <a href="#/host" aria-current={path.startsWith('/host') ? 'page' : undefined}>강사 공간</a>}
      {account && <a href="#/profile" aria-current={path==='/profile'?'page':undefined}>내 정보</a>}
      {account ? <button type="button" onClick={logout}>로그아웃</button> : <a href="#/login">로그인</a>}
    </nav>
  </header><main className="workspace-page">{error && <p role="alert">{error}</p>}{page}</main>
    <footer><a href="#/health">개발환경 연결 확인</a></footer></>;
}

document.body.dataset.concept = 'b';
document.body.classList.add('atelier-hybrid');
const root = document.getElementById('root');
if (!root) throw new Error('Missing application root');
createRoot(root).render(<App />);
