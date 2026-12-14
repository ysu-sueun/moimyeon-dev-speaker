import { useEffect, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { api, ApiError, errorMessage } from './api';
import './styles.css';
import './atelier.css';
import './mvp-theme.css';
import { Catalog } from './Catalog';
import { CoursePresentation } from './CoursePresentation';
import './detail-theme.css';
import { RankedCreate, RankedPanel } from './ranked';
import { courseFilters, HostMetrics, HostTable, MyRequests } from './Workspace';
import type { Enrollment, HostCount, HostCourse } from './Workspace';

type Account = { id: number; name: string; email: string; role: string; hostBio: string | null };
type Course = { id: number; title: string; region: string; price: number; status: string };
type Detail = {
  course: Course; description: string; minCapacity: number; maxCapacity: number;
  ranked: boolean; owned: boolean; myEnrollment: string | null; addressDetail: string | null; category?: string; hostName?: string;
  slots: { id: number; startsAt: string; decisionAt: string; activeCount: number; status: string }[];
};

const statuses: Record<string, string> = {
  RECRUITING: '모집 중', CONFIRMED: '확정', CANCELLED: '취소',
  COMPLETED: '완료', OPEN: '신청 가능', AWAITING_HOST: '강사 결정 대기',
  CLOSED: '마감', PENDING: '신청 대기', RELEASED: '신청 해제',
  PAYMENT_FAILED: '결제 실패', NO_SHOW: '미참석',
};
const status = (value: string) => statuses[value] ?? value;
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

function HostWorkspace() {
  const [cursors,setCursors]=useState<number[]>([]);
  const [query,setQuery]=useState('');
  const [filter,setFilter]=useState('');
  const params=new URLSearchParams({q:query.trim(),status:filter});
  const before=cursors.at(-1);
  if(before)params.set('before',String(before));
  const path='/host/courses?'+params.toString();
  return <div className="service-workspace">
    <div className="service-heading"><div><h1>강사 공간</h1><p>클래스별 모집 일정과 신청 현황을 관리하세요.</p></div><a className="workspace-link primary-link" href="#/host/new">클래스 등록</a></div>
    <Resource<HostCount[]> path="/host/course-counts">{counts=><HostMetrics counts={counts}/>}</Resource>
    <section className="service-panel" aria-labelledby="host-list-title">
      <div className="service-panel-title host-list-title">
        <h2 id="host-list-title">내 클래스</h2>
        <input type="search" aria-label="내 클래스명 검색" placeholder="클래스명 검색" value={query} onChange={event=>{setQuery(event.target.value);setCursors([]);}}/>
      </div>
      <div className="workspace-filters" role="group" aria-label="클래스 모집 상태 필터">{courseFilters.map(({key,label})=>
        <button type="button" key={key} aria-pressed={filter===key} onClick={()=>{setFilter(key);setCursors([]);}}>{label}</button>
      )}</div>
      <Resource<HostCourse[]> key={path} path={path}>{courses=><>
        <HostTable courses={courses}/>
        {(cursors.length>0||courses.length===20)&&<nav className="host-pager" aria-label="내 클래스 페이지">
          {cursors.length>0&&<button type="button" onClick={()=>setCursors(previous=>previous.slice(0,-1))}>이전</button>}
          {courses.length===20&&<button type="button" onClick={()=>setCursors(previous=>[...previous,courses[19].id])}>다음</button>}
        </nav>}
      </>}</Resource>
    </section>
  </div>;
}

function CourseDetail({ id, account, host }: { id: string; account: Account | null; host: boolean }) {
  const path = (host ? '/host/courses/' : '/courses/') + id;
  const [version, setVersion] = useState(0);
  return <Resource<Detail> key={path + ':' + (account?.id ?? 'guest')} path={path} refresh={version}>{detail => <>
    <CoursePresentation data={{...detail.course,description:detail.description,minCapacity:detail.minCapacity,maxCapacity:detail.maxCapacity,addressDetail:detail.addressDetail,category:detail.category,hostName:detail.hostName}}
      panel={detail.ranked ? <RankedPanel id={id} owner={detail.owned} loggedIn={!!account} price={detail.course.price} onStatusChange={() => setVersion(value => value + 1)} /> : <section className="booking-panel"><h2>날짜 후보 · 한국 시각</h2><ul className="cards">{detail.slots.map(slot => <li key={slot.id}>{slot.startsAt.replace('T',' ')} · {slot.activeCount}명 · {status(slot.status)}{host && <p>판정 시각 · {slot.decisionAt.replace('T',' ')}</p>}</li>)}</ul></section>} />
    <div className="detail-return">{host ? <a href="#/host">강사 공간으로</a>
      : detail.owned ? <a className="button" href={`#/host/courses/${id}`}>내 클래스 관리</a>
      : detail.myEnrollment ? <a href="#/mine">내 신청 보기 · {status(detail.myEnrollment)}</a>
      : !account ? <a href="#/login">로그인</a>
      : detail.ranked ? null : <p>기존 형식으로 등록된 클래스입니다.</p>}</div>
  </>}</Resource>;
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
  const host = account?.role === 'HOST';
  const detail = /^\/(host\/)?courses\/(\d+)$/.exec(path);
  let page: ReactNode = <p>페이지를 찾을 수 없습니다.</p>;
  if (!ready) page = <p role="status">불러오는 중…</p>;
  else if (path === '/') page = <Catalog />;
  else if (path === '/health') page = <Health />;
  else if (path === '/login') page = account ? <a href="#/profile">내 정보로</a> : <Login onLogin={setAccount} />;
  else if (path === '/profile' && account) page = <Profile account={account} onChange={setAccount} />;
  else if (path === '/mine' && account) page = <Resource<Enrollment[]> key={account.id} path="/me/ranked-applications">{ranked=>
    <Resource<Enrollment[]> path="/me/enrollments">{legacy=><MyRequests ranked={ranked} legacy={legacy}/>}</Resource>
  }</Resource>;
  else if (path === '/host' && host) page = <HostWorkspace key={account.id}/>;
  else if (path === '/host/new' && host) page = <RankedCreate />;
  else if (detail && (!detail[1] || host)) page = <CourseDetail id={detail[2]} account={account} host={!!detail[1]} />;
  else if (path.startsWith('/host') || path === '/mine' || path === '/profile') {
    page = account ? <a href="#/profile">강사 등록은 내 정보에서 할 수 있습니다.</a> : <a href="#/login">로그인이 필요합니다.</a>;
  }

  async function logout() {
    try {
      await api('/auth/logout', {});
      setAccount(null);
      location.hash = '/';
    } catch (issue) { setError(errorMessage(issue)); }
  }

  return <><div className="atelier-topline">취향을 발견하는 시간, 모이면 아틀리에</div><header className="site-header"><a className="brand" href="#/">모이면 <span className="brand-sub">atelier</span></a>
    <nav aria-label="주 메뉴">
      <a href="#/">클래스</a>
      {account && <><a href="#/mine" aria-current={path==='/mine'?'page':undefined}>내 신청</a><a href="#/profile">내 정보</a></>}
      {host && <a href="#/host" aria-current={path.startsWith('/host')?'page':undefined}>강사 공간</a>}
      {account ? <button type="button" onClick={logout}>로그아웃</button> : <a href="#/login">로그인</a>}
    </nav>
  </header><main className={path==='/'?'catalog-main':(path==='/mine'&&account||path==='/host'&&host)?'service-main':'workspace-page'}>{error && <p role="alert">{error}</p>}{page}</main>
    <footer><a href="#/health">개발환경 연결 확인</a></footer></>;
}

document.body.dataset.concept = 'b';
document.body.classList.add('atelier-hybrid');
const root = document.getElementById('root');
if (!root) throw new Error('Missing application root');
createRoot(root).render(<App />);
