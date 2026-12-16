// 7a 강사 화면: 강사 프로필, 내 일정(달력·요일별 가능 시간·외부 일정), 받은 섭외 요청함과 수락·거절 (요구서 5-1, 5-4).
// 결정 021 B: speaker-app 에 없는 화면이라 같은 색·카드·달력 모양으로 새로 그렸다. 동작은 7a 그대로.
import { useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import { api, errorMessage } from './api.ts';
import { TimeFields } from './TimeFields.tsx';
import { Form, Problem, Resource } from './ui.tsx';
import {
  BLOCK_KIND, DECLINE_REASONS, FEE_TYPE, WEEKDAYS, WEEKDAY_LABEL, checkRules, dateLabel, dayStatus, hitsBookings, monthCells,
  onDate, profileInput, shiftMonth, sortRules, span, when,
} from './instructor.ts';
import type { Block, Booking, Item, OwnCalendar, ProfileForm, RuleRow } from './instructor.ts';

export type Account = { id: number; name: string; email: string; phone: string | null; role: string };

type Options = { fields: Item[]; sido: Item[] };
type OwnProfile = {
  intro: string; fields: Item[]; mainTopics: string; careerSummary: string; baseSido: string; baseSigungu: string | null;
  regions: { sido: string; sidoName: string; sigungu: string }[]; feeType: string; feeAmount: number | null;
  contact: { phone: string; email: string };
  jobTitle: string | null; lectureHistory: string | null; specialties: { field: string; fieldLabel: string; tag: string }[];
};
type Slot = { id: number; rank: number; startsAt: string; endsAt: string; status: string; nowAvailable: boolean | null; unavailableReason: string | null };
type Summary = { id: number; orgName: string; topic: string; status: string; statusLabel: string; responseDueAt: string; createdAt: string; slots: Slot[] };
type Page = { items: Summary[]; nextCursor: number | null };
type Detail = Summary & {
  contactName: string; contactPhone: string; requestNote: string | null; audience: string; expectedHeadcount: number;
  sidoName: string; sigungu: string; addressDetail: string; budget: number | null; declineReason: string | null;
  declineNote: string | null; respondedAt: string | null; booking: Booking | null;
};

const SLOT_STATUS: Record<string, string> = { OPEN: '선택 가능', SELECTED: '확정한 일정', RELEASED: '해제', CLOSED_BY_CONFLICT: '자동 마감' };
const BOOKING_STATUS: Record<string, string> = { CONFIRMED: '확정', COMPLETED: '강의 완료', CANCELLED: '취소' };
const WHOLE = '*';
/** 강사 달력 칸의 상태 → speaker-app 달력 색 (확정=주황, 가능=초록, 막힘=빨강, 쉬는 날=회색). */
const TONE_CLASS: Record<string, string> = { booked: 'mixed', open: 'open', closed: 'closed', off: 'none' };
const slotsText = (slots: { rank: number; startsAt: string; endsAt: string }[]) =>
  slots.length === 1 ? span(slots[0].startsAt, slots[0].endsAt) : slots.map(s => `${s.rank}순위 ${span(s.startsAt, s.endsAt)}`).join(' / ');

/** 강사 공간 탭. 강사 프로필이 없으면(USER) 프로필 등록만 열린다. */
export function HostSpace({ account, path, onAccount }: { account: Account; path: string; onAccount: (a: Account) => void }) {
  const isHost = account.role === 'HOST';
  const detail = path.match(/^\/host\/requests\/(\d+)$/);
  let page: ReactNode;
  if (path === '/host/profile') page = <ProfileEditor account={account} onAccount={onAccount} />;
  else if (!isHost) page = <p>강사 공간을 쓰려면 먼저 <a href="#/host/profile">강사 프로필을 등록</a>하세요.</p>;
  else if (path === '/host') page = <MySchedule />;
  else if (path === '/host/requests') page = <Inbox />;
  // key: 다른 요청으로 옮기면 고른 희망 일정·안내 문구가 남지 않게 새로 만든다.
  else if (detail) page = <RequestDetail key={detail[1]} id={Number(detail[1])} />;
  else page = <p>페이지를 찾을 수 없습니다.</p>;
  const tab = (href: string, label: string, active: boolean) =>
    <a href={'#' + href} aria-current={active ? 'page' : undefined}>{label}</a>;
  return <section className="host-space">
    <div className="page-head"><div><h1>강사 공간</h1><p>요청 받을 수 있는 시간을 관리하고 받은 섭외 요청에 응답합니다.</p></div></div>
    <nav className="pills" aria-label="강사 공간 메뉴">
      {isHost && tab('/host', '내 일정', path === '/host')}
      {isHost && tab('/host/requests', '받은 요청', path.startsWith('/host/requests'))}
      {tab('/host/profile', '강사 프로필', path === '/host/profile')}
    </nav>
    {page}
  </section>;
}

// ---------- 강사 프로필 ----------

function emptyForm(account: Account): ProfileForm {
  return { intro: '', fields: [], mainTopics: '', careerSummary: '', baseSido: '', baseSigungu: '', regions: [{ sido: '', sigungu: '' }],
    feeType: 'NEGOTIABLE', feeAmount: '', contactPhone: account.phone ?? '', contactEmail: account.email,
    jobTitle: '', lectureHistory: '', specialties: {} };
}

function toForm(p: OwnProfile): ProfileForm {
  return { intro: p.intro, fields: p.fields.map(f => f.code), mainTopics: p.mainTopics, careerSummary: p.careerSummary,
    baseSido: p.baseSido, baseSigungu: p.baseSigungu ?? '',
    regions: p.regions.map(r => ({ sido: r.sido, sigungu: r.sigungu === WHOLE ? '' : r.sigungu })),
    feeType: p.feeType, feeAmount: p.feeAmount == null ? '' : String(p.feeAmount), contactPhone: p.contact.phone, contactEmail: p.contact.email,
    jobTitle: p.jobTitle ?? '', lectureHistory: p.lectureHistory ?? '',
    specialties: (p.specialties ?? []).reduce<Record<string, string>>((all, s) => ({ ...all, [s.field]: all[s.field] ? `${all[s.field]}, ${s.tag}` : s.tag }), {}) };
}

function ProfileEditor({ account, onAccount }: { account: Account; onAccount: (a: Account) => void }) {
  const [options, setOptions] = useState<Options>();
  const [form, setForm] = useState<ProfileForm>();
  const [existing, setExisting] = useState(false);
  const [loadError, setLoadError] = useState('');
  const [error, setError] = useState<unknown>(null);
  const [saved, setSaved] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let active = true;
    Promise.all([
      api<Options>('/instructors/options'),
      api<OwnProfile>('/me/instructor-profile').then(p => p, (e: unknown) => {
        if ((e as { status?: number }).status === 404) return null;
        throw e;
      }),
    ]).then(([o, p]) => {
      if (!active) return;
      setOptions(o);
      setExisting(p != null);
      setForm(p ? toForm(p) : emptyForm(account));
    }, e => { if (active) setLoadError(errorMessage(e)); });
    return () => { active = false; };
  }, [account]);

  if (loadError) return <p role="alert">{loadError}</p>;
  if (!options || !form) return <p role="status">불러오는 중…</p>;
  const set = (fields: Partial<ProfileForm>) => { setSaved(''); setForm({ ...form, ...fields }); };
  const setRegion = (i: number, fields: Partial<ProfileForm['regions'][number]>) =>
    set({ regions: form.regions.map((r, j) => j === i ? { ...r, ...fields } : r) });

  async function save() {
    if (busy || !form) return;
    setBusy(true); setError(null); setSaved('');
    try {
      const body = profileInput(form);
      const result = await api<OwnProfile>('/me/instructor-profile', body, 'PUT');
      setForm(toForm(result));
      const first = !existing;
      setExisting(true);
      onAccount(await api<Account>('/me'));
      setSaved(first ? '강사 프로필을 등록했습니다. 이제 내 일정에서 가능 시간을 등록하세요.' : '저장했습니다.');
    } catch (problem) { setError(problem); }
    finally { setBusy(false); }
  }

  const sidoSelect = (value: string, onChange: (v: string) => void, label: string) =>
    <select aria-label={label} value={value} onChange={e => onChange(e.target.value)}>
      <option value="">시/도 선택</option>
      {options.sido.map(s => <option key={s.code} value={s.code}>{s.label}</option>)}
    </select>;

  return <form className="panel stack host-profile" onSubmit={e => { e.preventDefault(); void save(); }}>
    <h2>{existing ? '강사 프로필 수정' : '강사 프로필 등록'}</h2>
    <p className="hint">섭외자가 강사 찾기 카드와 강사 대화상자에서 보는 정보입니다. 연락처는 섭외가 확정된 섭외자에게만 보입니다.</p>
    <div className="form-grid">
      <label>직업·활동<input name="jobTitle" maxLength={30} placeholder="예: 기업교육 강사" value={form.jobTitle} onChange={e => set({ jobTitle: e.target.value })} /></label>
      <label>대표 강의<input name="mainTopics" maxLength={300} placeholder="예: 신임 팀장 피드백 실습" value={form.mainTopics} onChange={e => set({ mainTopics: e.target.value })} /></label>
    </div>
    <label>소개<textarea name="intro" maxLength={1000} rows={3} value={form.intro} onChange={e => set({ intro: e.target.value })} /></label>
    <fieldset><legend>강의 분야 (여러 개 선택)와 세부 분야</legend>
      <div className="choice-grid">{options.fields.map(f => <label key={f.code} className="choice">
        <input type="checkbox" checked={form.fields.includes(f.code)}
          onChange={e => set({ fields: e.target.checked ? [...form.fields, f.code] : form.fields.filter(c => c !== f.code) })} />{f.label}
      </label>)}</div>
      {form.fields.length > 0 && <p className="hint">세부 분야는 쉼표로 나눠 적습니다(모두 8개까지, 하나에 20자). 강사 찾기의 세부 분야 필터에 나옵니다.</p>}
      {options.fields.filter(f => form.fields.includes(f.code)).map(f => <label key={f.code}>{f.label} 세부 분야 (선택)
        <input aria-label={`${f.label} 세부 분야`} placeholder="예: 피드백, 1:1 면담" value={form.specialties[f.code] ?? ''}
          onChange={e => set({ specialties: { ...form.specialties, [f.code]: e.target.value } })} /></label>)}
    </fieldset>
    <label>약력<textarea name="careerSummary" maxLength={1000} rows={3} value={form.careerSummary} onChange={e => set({ careerSummary: e.target.value })} /></label>
    <label>출강 사례 (선택)<textarea name="lectureHistory" maxLength={500} rows={2} placeholder="예: IT 기업 리더 온보딩 · 사내 멘토 교육" value={form.lectureHistory}
      onChange={e => set({ lectureHistory: e.target.value })} /></label>
    <fieldset><legend>활동 지역</legend>
      <div className="row">{sidoSelect(form.baseSido, v => set({ baseSido: v }), '활동 지역 시/도')}
        <input aria-label="활동 지역 시/군/구" placeholder="시/군/구 (선택)" maxLength={30} value={form.baseSigungu}
          onChange={e => set({ baseSigungu: e.target.value })} /></div>
    </fieldset>
    <fieldset><legend>출강 가능 지역</legend>
      <p className="hint">시/군/구를 비우면 그 시/도 전체입니다.</p>
      {form.regions.map((r, i) => <div className="row" key={i}>
        {sidoSelect(r.sido, v => setRegion(i, { sido: v }), `출강 지역 ${i + 1} 시/도`)}
        <input aria-label={`출강 지역 ${i + 1} 시/군/구`} placeholder="시/군/구 (비우면 전체)" maxLength={30} value={r.sigungu}
          onChange={e => setRegion(i, { sigungu: e.target.value })} />
        {form.regions.length > 1 && <button type="button" className="secondary"
          onClick={() => set({ regions: form.regions.filter((_, j) => j !== i) })}>삭제</button>}
      </div>)}
      <div><button type="button" className="secondary" onClick={() => set({ regions: [...form.regions, { sido: '', sigungu: '' }] })}>지역 추가</button></div>
    </fieldset>
    <fieldset><legend>강의료 기준</legend>
      <div className="row">{Object.entries(FEE_TYPE).map(([code, label]) => <label key={code} className="choice">
        <input type="radio" name="feeType" checked={form.feeType === code}
          onChange={() => set({ feeType: code, feeAmount: code === 'NEGOTIABLE' ? '' : form.feeAmount })} />{label}
      </label>)}
        {form.feeType !== 'NEGOTIABLE' && <label>금액(원)<input name="feeAmount" inputMode="numeric" value={form.feeAmount}
          onChange={e => set({ feeAmount: e.target.value })} /></label>}
      </div>
    </fieldset>
    <fieldset><legend>연락처</legend>
      <p className="hint">섭외가 확정된 섭외자에게만 보입니다. 처음에는 계정의 전화번호·이메일로 채워 둡니다.</p>
      <div className="form-grid">
        <label>전화번호<input name="contactPhone" type="tel" maxLength={20} value={form.contactPhone} onChange={e => set({ contactPhone: e.target.value })} /></label>
        <label>이메일<input name="contactEmail" type="email" maxLength={255} value={form.contactEmail} onChange={e => set({ contactEmail: e.target.value })} /></label>
      </div>
    </fieldset>
    <Problem error={error} />
    {saved && <p role="status">{saved} {saved.includes('내 일정') && <a className="secondary" href="#/host">내 일정으로</a>}</p>}
    <button className="primary" disabled={busy}>{busy ? '처리 중…' : existing ? '저장' : '강사로 등록'}</button>
  </form>;
}

// ---------- 내 일정 ----------

function MySchedule() {
  const [month, setMonth] = useState<string>();
  const [today, setToday] = useState<string>();
  const [refresh, setRefresh] = useState(0);
  const [selected, setSelected] = useState<string>();

  // 첫 조회는 기간 없이 보내 서버 시계의 "오늘"을 받는다(브라우저 시계와 다를 수 있음).
  useEffect(() => {
    api<OwnCalendar>('/me/schedule').then(c => { setToday(c.from); setMonth(m => m ?? c.from.slice(0, 7)); setSelected(s => s ?? c.from); },
      () => setMonth(new Date().toISOString().slice(0, 7)));
  }, []);
  if (!month) return <p role="status">불러오는 중…</p>;
  const { from, to, cells } = monthCells(month);
  const reload = () => setRefresh(r => r + 1);
  return <Resource<OwnCalendar> path={`/me/schedule?from=${from}&to=${to}`} refresh={refresh}>{calendar => {
    const days = new Map(calendar.days.map(d => [d.date, d]));
    const day = selected && days.get(selected);
    return <div className="host-grid"><div>
      <section aria-label="내 일정 달력" className="panel calendar">
        <h2>내 일정</h2>
        <div className="calendar-nav">
          <button type="button" className="secondary" onClick={() => setMonth(shiftMonth(month, -1))}>이전 달</button>
          <strong aria-live="polite">{month.slice(0, 4)}년 {Number(month.slice(5))}월</strong>
          <button type="button" className="secondary" onClick={() => setMonth(shiftMonth(month, 1))}>다음 달</button>
        </div>
        <p className="hint">섭외 요청은 {dateLabel(calendar.firstBookableDate)}부터 {dateLabel(calendar.lastVisibleDate)}까지 받습니다.
          확정 강의와 외부 강의 앞뒤의 이동 여유 시간은 요청 받을 수 있는 시간에서 빠집니다.</p>
        <div className="calendar-grid">
          {WEEKDAYS.map(w => <span key={w} className="weekday">{WEEKDAY_LABEL[w]}</span>)}
          {cells.map((date, i) => {
            if (!date) return <span key={'gap' + i} />;
            const d = days.get(date);
            const status = d ? dayStatus(d, calendar.bookings) : { tone: 'off' as const, label: '' };
            return <button type="button" key={date} className={`calendar-day ${status.label === '기간 밖' ? 'none' : TONE_CLASS[status.tone]}${date === today ? ' today' : ''}`}
              aria-pressed={date === selected} aria-label={`${dateLabel(date)} ${status.label}`} onClick={() => setSelected(date)}>
              <b>{Number(date.slice(8))}</b><small>{status.label}</small>
            </button>;
          })}
        </div>
        <div className="calendar-legend"><span><i className="mixed" />확정 강의</span><span><i className="open" />요청 가능</span>
          <span><i className="closed" />모두 막힘</span><span><i className="none" />쉬는 날·기간 밖</span></div>
      </section>
      {day && <DayPanel date={day.date} calendar={calendar} onChange={reload} />}
    </div><div>
      <RulesEditor rules={calendar.rules} onSaved={reload} />
      <BlockForm bookings={calendar.bookings} defaultDate={selected ?? from} onSaved={reload} />
    </div></div>;
  }}</Resource>;
}

function DayPanel({ date, calendar, onChange }: { date: string; calendar: OwnCalendar; onChange: () => void }) {
  const day = calendar.days.find(d => d.date === date)!;
  const lectures = onDate(date, calendar.bookings);
  const blocks = onDate(date, calendar.blocks);
  const [error, setError] = useState<unknown>(null);
  async function remove(block: Block) {
    if (!window.confirm(`${BLOCK_KIND[block.kind]} ${span(block.startsAt, block.endsAt)} 일정을 지울까요?`)) return;
    try { await api(`/me/schedule-blocks/${block.id}`, undefined, 'DELETE'); setError(null); onChange(); }
    catch (problem) { setError(problem); }
  }
  const windows = (list: { start: string; end: string }[]) => list.length ? list.map(w => `${w.start}~${w.end}`).join(', ') : '없음';
  return <section aria-label="선택한 날짜" className="panel">
    <h2>{dateLabel(date)}</h2>
    <dl>
      <dt>가능 시간(요일 규칙)</dt><dd>{windows(day.rules)}</dd>
      <dt>요청 받을 수 있는 시간</dt><dd>{day.bookable ? windows(day.open) : '요청 기간 밖'}</dd>
    </dl>
    <h3>확정 강의</h3>
    {lectures.length ? <ul className="record-list">{lectures.map(b => <li key={b.id}>{span(b.startsAt, b.endsAt)} · {BOOKING_STATUS[b.status] ?? b.status}</li>)}</ul> : <p className="hint">없음</p>}
    <h3>외부 일정</h3>
    {blocks.length ? <ul className="record-list">{blocks.map(b => <li key={b.id}>
      {BLOCK_KIND[b.kind]} {span(b.startsAt, b.endsAt)}{b.memo ? ` · ${b.memo}` : ''}
      {' '}<button type="button" className="secondary" onClick={() => remove(b)}>삭제</button>
    </li>)}</ul> : <p className="hint">없음</p>}
    <Problem error={error} />
  </section>;
}

function RulesEditor({ rules, onSaved }: { rules: RuleRow[]; onSaved: () => void }) {
  const [rows, setRows] = useState<RuleRow[]>(() => sortRules(rules));
  const [error, setError] = useState<unknown>(null);
  const [saved, setSaved] = useState('');
  const [busy, setBusy] = useState(false);
  const [dirty, setDirty] = useState(false);
  // 서버에서 다시 읽은 규칙으로 맞춘다(수정 중이면 덮지 않음).
  useEffect(() => { if (!dirty) setRows(sortRules(rules)); }, [rules, dirty]);
  const change = (next: RuleRow[]) => { setRows(next); setDirty(true); setSaved(''); };

  async function save() {
    if (busy) return;
    const problem = checkRules(rows);
    if (problem) { setError(new Error(problem)); return; }
    setBusy(true); setError(null);
    try {
      const result = await api<RuleRow[]>('/me/availability', { rules: rows }, 'PUT');
      setRows(sortRules(result)); setDirty(false); setSaved('가능 시간을 저장했습니다.'); onSaved();
    } catch (p) { setError(p); }
    finally { setBusy(false); }
  }

  return <section aria-label="요일별 가능 시간" className="panel">
    <h2>요일별 가능 시간</h2>
    <p className="hint">매주 반복되는 강의 가능 시간입니다. 확정된 강의가 있는 시간은 뺄 수 없습니다.</p>
    {WEEKDAYS.map(w => {
      const mine = rows.map((r, i) => ({ r, i })).filter(x => x.r.weekday === w);
      return <div key={w} className="rule-day">
        <strong>{WEEKDAY_LABEL[w]}</strong>
        <div>
          {mine.length === 0 && <span className="hint">쉬는 날</span>}
          {mine.map(({ r, i }) => <div key={i} className="rule-row" aria-label={`${WEEKDAY_LABEL[w]}요일 가능 시간`}>
            <TimeFields range={r} clock12={false} onChange={range => change(rows.map((x, j) => j === i ? { ...x, ...range } : x))} />
            <button type="button" className="secondary" onClick={() => change(rows.filter((_, j) => j !== i))}>삭제</button>
          </div>)}
          <button type="button" className="secondary" onClick={() => change([...rows, { weekday: w, start: '09:00', end: '18:00' }])}>
            {WEEKDAY_LABEL[w]}요일 시간 추가</button>
        </div>
      </div>;
    })}
    <Problem error={error} />
    {saved && <p role="status">{saved}</p>}
    <button type="button" className="primary" disabled={busy} onClick={save}>{busy ? '처리 중…' : '가능 시간 저장'}</button>
  </section>;
}

function BlockForm({ bookings, defaultDate, onSaved }: { bookings: Booking[]; defaultDate: string; onSaved: () => void }) {
  const [startsAt, setStartsAt] = useState(defaultDate + 'T10:00');
  const [endsAt, setEndsAt] = useState(defaultDate + 'T12:00');
  const [saved, setSaved] = useState('');
  useEffect(() => { setStartsAt(defaultDate + 'T10:00'); setEndsAt(defaultDate + 'T12:00'); }, [defaultDate]);
  const hits = startsAt && endsAt ? hitsBookings(startsAt, endsAt, bookings) : [];
  return <section aria-label="외부 일정 등록" className="panel block-form">
    <h2>외부 일정 등록</h2>
    <p className="hint">다른 경로로 잡힌 강의나 개인 일정을 넣으면 그 시간은 섭외 요청을 받지 않습니다. 외부 강의는 앞뒤 이동 여유 시간도 막힙니다.</p>
    <Form className="stack" label="외부 일정 등록" action={async data => {
      setSaved('');
      const block = await api<Block>('/me/schedule-blocks', {
        kind: data.get('kind'), startsAt, endsAt, memo: String(data.get('memo') ?? '').trim() || null,
      });
      setSaved(`${BLOCK_KIND[block.kind]} ${span(block.startsAt, block.endsAt)}을(를) 등록했습니다.`);
      onSaved();
    }}>
      <label>종류<select name="kind" defaultValue="EXTERNAL_LECTURE">
        {Object.entries(BLOCK_KIND).map(([code, label]) => <option key={code} value={code}>{label}</option>)}
      </select></label>
      <div className="form-grid">
        <label>시작<input type="datetime-local" required value={startsAt} onChange={e => { setStartsAt(e.target.value); setSaved(''); }} /></label>
        <label>종료<input type="datetime-local" required value={endsAt} onChange={e => { setEndsAt(e.target.value); setSaved(''); }} /></label>
      </div>
      <label>메모 (선택)<input name="memo" maxLength={200} /></label>
      {hits.length > 0 && <p className="warning">이 시간에 확정된 강의가 있어 등록되지 않습니다: {hits.map(b => span(b.startsAt, b.endsAt)).join(', ')}</p>}
    </Form>
    {saved && <p role="status">{saved}</p>}
  </section>;
}

// ---------- 받은 섭외 요청 ----------

const BOXES = [
  { box: 'PENDING', label: '응답 필요' }, { box: 'ACCEPTED', label: '확정' }, { box: 'PAST', label: '지난 요청' },
] as const;

function Inbox() {
  const [box, setBox] = useState<string>('PENDING');
  const [pages, setPages] = useState<Page[]>([]);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function load(before: number | null) {
    setBusy(true); setError('');
    try {
      const page = await api<Page>(`/me/received-requests?box=${box}${before ? `&before=${before}` : ''}`);
      setPages(previous => before ? [...previous, page] : [page]);
    } catch (problem) { setError(errorMessage(problem)); }
    finally { setBusy(false); }
  }
  useEffect(() => { setPages([]); void load(null); }, [box]);

  const items = pages.flatMap(p => p.items);
  const next = pages.at(-1)?.nextCursor ?? null;
  return <section aria-label="받은 섭외 요청" className="inbox">
    <div className="pills" role="tablist">
      {BOXES.map(b => <button key={b.box} type="button" role="tab" aria-selected={box === b.box} onClick={() => setBox(b.box)}>{b.label}</button>)}
    </div>
    {error && <p role="alert" className="problem">{error}</p>}
    {!error && pages.length === 0 && <p role="status">불러오는 중…</p>}
    {pages.length > 0 && items.length === 0 && <p className="empty-note">요청이 없습니다.</p>}
    <ul className="list request-list">{items.map(r => {
      const open = r.slots.filter(s => s.status === 'OPEN');
      const blocked = open.filter(s => s.nowAvailable === false).length;
      return <li key={r.id}><a href={`#/host/requests/${r.id}`}>
        <span><strong>{r.orgName}</strong> · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></span>
        <small>{slotsText(r.slots)}</small>
        {r.status === 'PENDING' && <small>응답 기한 {when(r.responseDueAt)}까지{blocked ? ` · 지금 불가한 희망 일정 ${blocked}개` : ''}</small>}
      </a></li>;
    })}</ul>
    {next && <button type="button" className="secondary more" disabled={busy} onClick={() => load(next)}>더 보기</button>}
  </section>;
}

function RequestDetail({ id }: { id: number }) {
  const [refresh, setRefresh] = useState(0);
  const [notice, setNotice] = useState('');
  const [problem, setProblem] = useState<unknown>(null);
  // 수락·거절 뒤에는 성공이든 409든 다시 읽는다(만료·자동 마감으로 상태가 바뀌었을 수 있음).
  const done = (message: string, error: unknown = null) => { setNotice(message); setProblem(error); setRefresh(x => x + 1); };
  return <Resource<Detail> path={`/me/received-requests/${id}`} refresh={refresh}>{r => <article className="request-detail">
    <a className="back" href="#/host/requests">← 받은 요청 목록</a>
    <section className="panel">
    <h2>{r.orgName} · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></h2>
    {notice && <p role="status">{notice}</p>}
    <Problem error={problem} />
    <dl>
      <dt>담당자</dt><dd>{r.contactName} · {r.contactPhone}</dd>
      <dt>대상·인원</dt><dd>{r.audience} · {r.expectedHeadcount}명</dd>
      <dt>장소</dt><dd>{r.sidoName} {r.sigungu} {r.addressDetail}</dd>
      <dt>예산</dt><dd>{r.budget == null ? '미정' : r.budget.toLocaleString('ko-KR') + '원'}</dd>
      {r.requestNote && <><dt>요청 사항</dt><dd className="pre">{r.requestNote}</dd></>}
      <dt>받은 시각</dt><dd>{when(r.createdAt)}</dd>
      {r.status === 'PENDING' && <><dt>응답 기한</dt><dd>{when(r.responseDueAt)}까지</dd></>}
      {r.booking && <><dt>확정 일정</dt><dd>{span(r.booking.startsAt, r.booking.endsAt)} · {BOOKING_STATUS[r.booking.status] ?? r.booking.status}
        {' '}<a href="#/host">내 일정에서 보기</a></dd></>}
      {r.declineReason && <><dt>거절 사유</dt><dd>{DECLINE_REASONS.find(d => d.code === r.declineReason)?.label}{r.declineNote ? ` · ${r.declineNote}` : ''}</dd></>}
    </dl>
    </section>
    {r.status === 'PENDING'
      ? <Respond key={r.id} request={r} onDone={done} />
      : <SlotList slots={r.slots} />}
  </article>}</Resource>;
}

function SlotList({ slots }: { slots: Slot[] }) {
  return <section aria-label="희망 일정" className="panel"><h2>희망 일정</h2><ul className="record-list">{slots.map(s =>
    <li key={s.id}>{slots.length > 1 ? `${s.rank}순위 ` : ''}{span(s.startsAt, s.endsAt)} · {SLOT_STATUS[s.status] ?? s.status}</li>)}</ul></section>;
}

function Respond({ request, onDone }: { request: Detail; onDone: (message: string, error?: unknown) => void }) {
  const choosable = request.slots.filter(s => s.status === 'OPEN' && s.nowAvailable !== false);
  const [slotId, setSlotId] = useState<number | undefined>(choosable[0]?.id);
  return <>
    <section aria-label="수락" className="panel">
      <h2>{request.slots.length > 1 ? '희망 일정 중 하나를 골라 수락' : '희망 일정으로 수락'}</h2>
      <Form className="stack" label="이 일정으로 수락" action={async () => {
        if (!slotId) throw new Error('수락할 희망 일정을 고르세요.');
        try {
          const r = await api<Detail>(`/me/received-requests/${request.id}/accept`, { slotId });
          onDone(`확정했습니다. ${r.booking ? span(r.booking.startsAt, r.booking.endsAt) + ' 강의가 ' : ''}내 일정에 기록되었습니다.`);
        } catch (problem) { onDone('', problem); }
      }}>
        <fieldset><legend>희망 일정</legend>{request.slots.map(s => {
          const selectable = s.status === 'OPEN' && s.nowAvailable !== false;
          return <label key={s.id} className={`choice slot ${selectable ? '' : 'disabled'}`}>
            <input type="radio" name="slot" value={s.id} disabled={!selectable} checked={slotId === s.id} onChange={() => setSlotId(s.id)} />
            {request.slots.length > 1 ? `${s.rank}순위 ` : ''}{span(s.startsAt, s.endsAt)}
            {s.status !== 'OPEN' ? ` · ${SLOT_STATUS[s.status] ?? s.status}` : s.nowAvailable === false ? ` · 지금 불가: ${s.unavailableReason}` : ''}
          </label>;
        })}</fieldset>
        {choosable.length === 0 && <p className="warning">지금 수락할 수 있는 희망 일정이 없습니다. 거절 사유를 골라 응답해 주세요.</p>}
      </Form>
    </section>
    <section aria-label="거절" className="panel">
      <h2>거절</h2>
      <Form className="stack" label="거절" action={async data => {
        if (!data.get('reason')) throw new Error('거절 사유를 고르세요.');
        try {
          await api(`/me/received-requests/${request.id}/decline`, { reason: data.get('reason'), note: String(data.get('note') ?? '').trim() || null });
          onDone('거절했습니다. 섭외자에게 사유가 보입니다.');
        } catch (problem) { onDone('', problem); }
      }}>
        <label>거절 사유<select name="reason" required defaultValue="">
          <option value="" disabled>사유 선택</option>
          {DECLINE_REASONS.map(d => <option key={d.code} value={d.code}>{d.label}</option>)}
        </select></label>
        <label>메모 (선택, 섭외자에게 보입니다)<textarea name="note" maxLength={300} rows={2} /></label>
      </Form>
    </section>
  </>;
}
