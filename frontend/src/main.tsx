import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, errorMessage } from './api.ts';
import { Field, Form } from './ui.tsx';
import { HostSpace } from './Host.tsx';
import type { Account } from './Host.tsx';
import { SearchPage, SentList, SentRequest } from './Client.tsx';
import { parseQuery } from './client.ts';
import './speaker.css';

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
  return <section className="auth panel">
    <h1>{signup ? '회원가입' : '로그인'}</h1>
    <p className="hint">{signup ? '가입하면 섭외 요청을 보낼 수 있습니다. 강사는 가입 후 강사 프로필을 등록합니다.' : '섭외 요청과 강사 공간은 로그인 후 쓸 수 있습니다.'}</p>
    {notice && <p role="status">{notice}</p>}
    <Form key={String(signup)} action={submit} label={signup ? '가입하기' : '로그인'}>
      {signup && <><Field name="name" label="이름" maxLength={50} />
        <Field name="phone" label="휴대전화" type="tel" maxLength={20} /></>}
      <Field name="email" label="이메일" type="email" maxLength={255} />
      <label>비밀번호<input name="password" type="password" required
        autoComplete={signup ? 'new-password' : 'current-password'} minLength={signup ? 8 : undefined} /></label>
    </Form>
    <button className="secondary switch" onClick={() => { setNotice(''); setSignup(!signup); }}>
      {signup ? '로그인으로 이동' : '회원가입'}
    </button>
  </section>;
}

// 7a: 역할 표시를 섭외 서비스 이름으로 바꿨다(USER = 섭외자, HOST = 강사, 결정 011).
function Profile({ account }: { account: Account }) {
  return <section className="panel">
    <h2>내 정보</h2>
    <dl>
      <dt>이름</dt><dd>{account.name}</dd>
      <dt>이메일</dt><dd>{account.email}</dd>
      {account.phone && <><dt>휴대전화</dt><dd>{account.phone}</dd></>}
      <dt>역할</dt><dd>{account.role === 'HOST' ? '강사 · 섭외 요청도 보낼 수 있습니다' : '섭외자'}</dd>
    </dl>
    <p className="hint" style={{ marginTop: 14 }}>{account.role === 'HOST'
      ? <a className="secondary" href="#/host">강사 공간으로</a>
      : <>강의를 하신다면 <a className="secondary" href="#/host/profile">강사 프로필 등록</a></>}</p>
  </section>;
}

function Health() {
  const [message, setMessage] = useState('');
  return <section className="panel"><h2>모이면 개발환경</h2><button className="primary" onClick={async () => {
    try {
      const health = await api<{ status: string }>('/health');
      setMessage(health.status === 'UP' ? '연결 성공 · Spring Boot가 응답했습니다.' : '상태 응답을 확인하세요.');
    } catch (error) { setMessage(errorMessage(error)); }
  }}>API 연결 확인</button><p role="status">{message}</p></section>;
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

  // 강사 대화상자를 열고 닫을 때는 검색 결과 위치를 그대로 둔다.
  const previous = useRef(path);
  useEffect(() => {
    const was = previous.current;
    previous.current = path;
    if (!path.startsWith('/instructors/') && !was.startsWith('/instructors/')) window.scrollTo(0, 0);
  }, [path]);
  const detail = path.match(/^\/instructors\/(\d+)$/);
  let page: ReactNode = <p>페이지를 찾을 수 없습니다.</p>;
  const login = <p className="empty-note">로그인이 필요합니다. <a className="secondary" href="#/login">로그인</a></p>;
  if (!ready) page = <p role="status">불러오는 중…</p>;
  else if (path === '/' || detail) page = null;   // 검색 화면(과 그 위의 강사 대화상자)은 아래에서 따로 그린다
  else if (path === '/requests' && account) page = <SentList status={new URLSearchParams(search).get('status') ?? ''} />;
  else if (/^\/requests\/\d+$/.test(path) && account) page = <SentRequest key={path} id={Number(path.split('/')[2])} />;
  else if (path.startsWith('/requests')) page = login;
  else if (path === '/health') page = <Health />;
  else if (path === '/login') page = account ? <p className="empty-note">이미 로그인했습니다. <a className="secondary" href="#/profile">내 정보로</a></p> : <Login onLogin={setAccount} />;
  else if (path === '/profile' && account) page = <Profile account={account} />;
  else if (path === '/profile') page = login;
  else if ((path === '/host' || path.startsWith('/host/')) && account) page = <HostSpace account={account} path={path} onAccount={setAccount} />;
  else if (path === '/host' || path.startsWith('/host/')) page = login;

  async function logout() {
    try {
      await api('/auth/logout', {});
      setAccount(null);
      location.hash = '/';
    } catch (issue) { setError(errorMessage(issue)); }
  }

  const searching = ready && page === null;
  return <>
    <header className="top"><div className="frame bar">
      <a href="#/" className="brand">모이면<span>강사 섭외</span></a>
      <nav aria-label="주 메뉴">
        <a href="#/" aria-current={path === '/' ? 'page' : undefined}>강사 찾기</a>
        {account && <a href="#/requests" aria-current={path.startsWith('/requests') ? 'page' : undefined}>보낸 요청</a>}
        {account?.role === 'HOST' && <a href="#/host" aria-current={path.startsWith('/host') ? 'page' : undefined}>강사 공간</a>}
        {account && <a href="#/profile" aria-current={path === '/profile' ? 'page' : undefined}>내 정보</a>}
        {account ? <button type="button" onClick={logout}>로그아웃</button> : <a href="#/login" aria-current={path === '/login' ? 'page' : undefined}>로그인</a>}
      </nav>
    </div></header>
    {error && <div className="alert-bar" role="alert"><div className="frame">{error}</div></div>}
    {searching
      ? <SearchPage query={parseQuery(search)} detailId={detail ? Number(detail[1]) : null} account={account} />
      : <main className="frame page">{page}</main>}
    <footer><div className="frame"><b>모이면</b><span>일정을 먼저 확인하는 강사 섭외 · 일정은 한국 시각 기준</span>
      <a href="#/health">개발환경 연결 확인</a></div></footer>
  </>;
}

const root = document.getElementById('root');
if (!root) throw new Error('Missing application root');
createRoot(root).render(<App />);
