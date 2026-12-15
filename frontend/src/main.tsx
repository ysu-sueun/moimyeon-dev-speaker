import { useEffect, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, errorMessage } from './api';
import './styles.css';
import './atelier.css';
import './mvp-theme.css';

type Account = { id: number; name: string; email: string; role: string; hostBio: string | null };
const currentPath = () => location.hash.slice(1) || '/';

// refresh 값이 바뀌면 화면을 유지한 채 다시 조회합니다. 재조회 실패 시 기존 데이터를 그대로 둡니다.
function Resource<T>({ path, refresh = 0, children }: {
  path: string; refresh?: number; children: (data: T) => ReactNode;
}) {
  const [result, setResult] = useState<{ data: T; path: string } | { error: string }>();
  useEffect(() => {
    let active = true;
    api<T>(path).then(
      data => { if (active) setResult({ data, path }); },
      error => {
        if (active) setResult(previous => previous && 'data' in previous && previous.path === path ? previous : { error: errorMessage(error) });
      },
    );
    return () => { active = false; };
  }, [path, refresh]);
  if (!result) return <p role="status">불러오는 중…</p>;
  if ('error' in result) return <p role="alert">{result.error}</p>;
  return children(result.data);
}

function Form({ children, action, label }: {
  children: ReactNode; action: (data: FormData) => Promise<void>; label: string;
}) {
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      await action(new FormData(event.currentTarget));
    } catch (problem) {
      setError(errorMessage(problem));
    } finally {
      setBusy(false);
    }
  }

  return <form onSubmit={submit}>{children}
    {error && <p role="alert">{error}</p>}
    <button disabled={busy}>{busy ? '처리 중…' : label}</button>
  </form>;
}

function Field({ name, label, type = 'text', maxLength }: {
  name: string; label: string; type?: string; maxLength?: number;
}) {
  return <label>{label}<input name={name} type={type} required maxLength={maxLength} /></label>;
}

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

function Profile({ account, onChange }: { account: Account; onChange: (a: Account) => void }) {
  const [saved, setSaved] = useState(false);
  return <>
    <h1>내 정보</h1>
    <p>{account.name} · {account.email}</p>
    <p>{account.role === 'HOST' ? '강사 · 다른 클래스 수강 가능' : '수강생'}</p>
    {account.role !== 'ADMIN' && <Form label={account.role === 'HOST' ? '강사 소개 저장' : '강사로 등록'}
      action={async data => {
        onChange(await api<Account>('/me/host-profile', { bio: data.get('bio') }));
        setSaved(true);
      }}>
      <label>강사 소개<textarea name="bio" maxLength={500} required defaultValue={account.hostBio ?? ''} /></label>
    </Form>}
    {saved && <p role="status">강사 소개를 저장했습니다.</p>}
  </>;
}

// 3b: 모집형 화면(클래스 목록·상세·신청·강사 공간)을 지웠다. 강사 찾기는 7b, 강사 일정·요청함은 7a단계에서 만든다.
function Home() {
  return <section>
    <h1>모이면 강사 섭외</h1>
    <p>강사의 가능 일정을 먼저 확인하고, 가능한 시간에만 섭외를 요청하는 서비스입니다.</p>
    <p role="status">강사 찾기와 섭외 요청 화면은 준비 중입니다.</p>
  </section>;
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
  const [path, setPath] = useState(currentPath);
  const [error, setError] = useState('');

  useEffect(() => {
    function navigate() { setPath(currentPath()); setError(''); }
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
  else if (path === '/') page = <Home />;
  else if (path === '/health') page = <Health />;
  else if (path === '/login') page = account ? <a href="#/profile">내 정보로</a> : <Login onLogin={setAccount} />;
  else if (path === '/profile' && account) page = <Profile account={account} onChange={setAccount} />;
  else if (path === '/profile') page = <a href="#/login">로그인이 필요합니다.</a>;

  async function logout() {
    try {
      await api('/auth/logout', {});
      setAccount(null);
      location.hash = '/';
    } catch (issue) { setError(errorMessage(issue)); }
  }

  return <><div className="atelier-topline">일정을 먼저 확인하는 강사 섭외, 모이면</div><header className="site-header"><a className="brand" href="#/">모이면</a>
    <nav aria-label="주 메뉴">
      <a href="#/">홈</a>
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
