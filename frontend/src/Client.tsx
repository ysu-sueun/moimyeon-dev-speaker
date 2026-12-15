// 7b 섭외자 화면: 강사 찾기, 강사 상세(가능 일정 달력·희망 일정 고르기·섭외 요청서), 보낸 요청 관리 (요구서 5-2, 5-3, 5-5, 6-2, 6-5).
import { useEffect, useState } from 'react';
import type { InputHTMLAttributes } from 'react';
import { api, errorMessage } from './api.ts';
import { Problem, Resource } from './ui.tsx';
import type { Account } from './Host.tsx';
import { WEEKDAYS, WEEKDAY_LABEL, dateLabel, feeText, monthCells, shiftMonth, span, when } from './instructor.ts';
import type { Item, Window } from './instructor.ts';
import {
  CLOSED_STATUSES, EMPTY_QUERY, MAX_SLOTS, STATUS_FILTERS, addSlot, checkQuery, dayTimes, endOptions, moveSlot, queryString, requestInput,
  retrySearch, startOptions,
} from './client.ts';
import type { RequestForm, SearchQuery, Slot } from './client.ts';

type Options = { fields: Item[]; sido: Item[] };
type RegionView = { sido: string; sidoName: string; sigungu: string };
type Card = { userId: number; name: string; fields: Item[]; mainTopics: string; baseSidoName: string; baseSigungu: string | null;
  regions: RegionView[]; feeType: string; feeAmount: number | null; windows: Window[] | null };
type SearchPage = { items: Card[]; nextCursor: number | null; date: string | null; dateBookable: boolean | null };
type PublicProfile = Omit<Card, 'windows'> & { intro: string; careerSummary: string };
type PublicDay = { date: string; available: boolean; windows: Window[] };
type PublicCalendar = { firstBookableDate: string; lastVisibleDate: string; days: PublicDay[] };
type SlotView = { id: number; rank: number; startsAt: string; endsAt: string; status: string };
type Summary = { id: number; instructorId: number; instructorName: string; orgName: string; topic: string; status: string; statusLabel: string;
  statusReason: string | null; responseDueAt: string; createdAt: string; slots: SlotView[] };
type SentPage = { items: Summary[]; nextCursor: number | null };
type SentDetail = Summary & { contactName: string; contactPhone: string; requestNote: string | null; audience: string; expectedHeadcount: number;
  sido: string; sidoName: string; sigungu: string; addressDetail: string; budget: number | null; declineNote: string | null;
  booking: { id: number; startsAt: string; endsAt: string; status: string } | null; instructorContact: { phone: string; email: string } | null };

const SLOT_STATUS: Record<string, string> = { OPEN: '응답 대기', SELECTED: '확정된 일정', RELEASED: '요청 종료', CLOSED_BY_CONFLICT: '자동 마감' };
const BOOKING_STATUS: Record<string, string> = { CONFIRMED: '확정', COMPLETED: '강의 완료', CANCELLED: '취소' };
const regionText = (regions: RegionView[]) => regions.map(r => r.sigungu === '*' ? `${r.sidoName} 전체` : `${r.sidoName} ${r.sigungu}`).join(', ');
const windowsText = (windows: Window[]) => windows.map(w => `${w.start}~${w.end}`).join(', ');

function useOptions() {
  const [options, setOptions] = useState<Options>();
  useEffect(() => { api<Options>('/instructors/options').then(setOptions, () => setOptions({ fields: [], sido: [] })); }, []);
  return options;
}

// ---------- 강사 찾기 ----------

export function Search({ query }: { query: SearchQuery }) {
  const options = useOptions();
  const [draft, setDraft] = useState(query);
  const [formError, setFormError] = useState('');
  const key = queryString(query);
  useEffect(() => setDraft(query), [key]); // 주소의 조건이 바뀔 때만 입력칸을 맞춘다
  const set = (fields: Partial<SearchQuery>) => { setFormError(''); setDraft({ ...draft, ...fields }); };
  const times = dayTimes();

  function submit() {
    const problem = checkQuery(draft);
    if (problem) { setFormError(problem); return; }
    location.hash = '/?' + queryString(draft);
  }

  return <section className="client-search">
    <h1>강사 찾기</h1>
    <p>원하는 날짜와 시간을 넣으면 그 시간에 섭외 요청을 받을 수 있는 강사만 보여 줍니다.</p>
    <form className="search-form" onSubmit={e => { e.preventDefault(); submit(); }}>
      <label>분야<select value={draft.field} onChange={e => set({ field: e.target.value })}>
        <option value="">전체</option>
        {options?.fields.map(f => <option key={f.code} value={f.code}>{f.label}</option>)}
      </select></label>
      <label>강의 장소 시/도<select value={draft.sido} onChange={e => set({ sido: e.target.value, sigungu: e.target.value ? draft.sigungu : '' })}>
        <option value="">전체</option>
        {options?.sido.map(s => <option key={s.code} value={s.code}>{s.label}</option>)}
      </select></label>
      <label>시/군/구<input value={draft.sigungu} maxLength={30} placeholder="예: 중구" disabled={!draft.sido}
        onChange={e => set({ sigungu: e.target.value })} /></label>
      <label>날짜<input type="date" value={draft.date} onChange={e => set({ date: e.target.value, ...(e.target.value ? {} : { start: '', end: '' }) })} /></label>
      <label>시작<select value={draft.start} disabled={!draft.date} onChange={e => set({ start: e.target.value })}>
        <option value="">시간 무관</option>{times.map(t => <option key={t} value={t}>{t}</option>)}
      </select></label>
      <label>종료<select value={draft.end} disabled={!draft.date} onChange={e => set({ end: e.target.value })}>
        <option value="">시간 무관</option>{times.slice(1).concat('23:59').map(t => <option key={t} value={t}>{t}</option>)}
      </select></label>
      <div className="search-actions">
        <button>검색</button>
        <button type="button" className="secondary" onClick={() => { setDraft(EMPTY_QUERY); setFormError(''); location.hash = '/'; }}>조건 지우기</button>
      </div>
    </form>
    {formError && <p role="alert">{formError}</p>}
    <SearchResults key={queryString(query)} query={query} />
  </section>;
}

function SearchResults({ query }: { query: SearchQuery }) {
  const [pages, setPages] = useState<SearchPage[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  async function load(after: number | null) {
    setBusy(true); setError(null);
    try {
      const qs = queryString(query);
      const page = await api<SearchPage>(`/instructors?${qs}${after ? `${qs ? '&' : ''}after=${after}` : ''}`);
      setPages(previous => after ? [...previous, page] : [page]);
    } catch (problem) { setError(problem); }
    finally { setBusy(false); }
  }
  useEffect(() => { void load(null); }, []);
  if (error && !pages.length) return <Problem error={error} />;
  if (!pages.length) return <p role="status">불러오는 중…</p>;
  const first = pages[0];
  const items = pages.flatMap(p => p.items);
  const next = pages.at(-1)!.nextCursor;
  const detailQuery = queryString({ date: query.date, start: query.start, end: query.end });
  return <section aria-label="검색 결과" className="search-results">
    {first.dateBookable === false
      ? <p role="status">{dateLabel(query.date)}은(는) 섭외 요청을 보낼 수 없는 날짜입니다(요청 마감이 지났거나 아직 공개되지 않은 날짜). 다른 날짜를 고르세요.</p>
      : <p role="status">{query.date ? `${dateLabel(query.date)}${query.start ? ` ${query.start}~${query.end}` : ''}에 가능한 ` : ''}강사 {items.length}명{next ? ' 이상' : ''}</p>}
    <ul className="instructor-cards">{items.map(c => <li key={c.userId}>
      <a href={`#/instructors/${c.userId}${detailQuery ? '?' + detailQuery : ''}`}>
        <span className="card-title"><strong>{c.name}</strong> · {c.fields.map(f => f.label).join(', ')}</span>
        <span>{c.mainTopics}</span>
        <small>활동 {c.baseSidoName}{c.baseSigungu ? ' ' + c.baseSigungu : ''} · 출강 {regionText(c.regions)}</small>
        <small>강의료 {feeText(c.feeType, c.feeAmount)}</small>
        {c.windows && <small className="available">{query.start ? `${query.start}~${query.end} 가능` : `그날 가능한 시간 ${windowsText(c.windows)}`}</small>}
      </a>
    </li>)}</ul>
    {items.length === 0 && first.dateBookable !== false && <p>조건에 맞는 강사가 없습니다. 날짜나 시간대를 바꿔 보세요.</p>}
    <Problem error={error} />
    {next && <button type="button" className="secondary" disabled={busy} onClick={() => load(next)}>더 보기</button>}
  </section>;
}

// ---------- 강사 상세 ----------

export function InstructorPage({ id, query, account }: { id: number; query: SearchQuery; account: Account | null }) {
  const [refresh, setRefresh] = useState(0);
  const [slots, setSlots] = useState<Slot[]>([]);
  return <Resource<PublicProfile> path={`/instructors/${id}`}>{p => <section className="instructor-page">
    <p><a href={'#/?' + queryString(query)}>강사 찾기로</a></p>
    <h1>{p.name}</h1>
    <dl className="profile">
      <dt>분야</dt><dd>{p.fields.map(f => f.label).join(', ')}</dd>
      <dt>대표 강의 주제</dt><dd>{p.mainTopics}</dd>
      <dt>소개</dt><dd className="pre">{p.intro}</dd>
      <dt>경력</dt><dd className="pre">{p.careerSummary}</dd>
      <dt>활동 지역</dt><dd>{p.baseSidoName}{p.baseSigungu ? ' ' + p.baseSigungu : ''}</dd>
      <dt>출강 가능 지역</dt><dd>{regionText(p.regions)}</dd>
      <dt>강의료</dt><dd>{feeText(p.feeType, p.feeAmount)}</dd>
      <dt>연락처</dt><dd className="hint">섭외가 확정되면 보입니다.</dd>
    </dl>
    <Resource<PublicCalendar> path={`/instructors/${id}/calendar`} refresh={refresh}>{calendar =>
      <SlotPicker calendar={calendar} query={query} slots={slots} onSlots={setSlots} />}</Resource>
    <RequestSection instructor={p} account={account} slots={slots} onSlots={setSlots} onConflict={() => setRefresh(r => r + 1)} />
  </section>}</Resource>;
}

function SlotPicker({ calendar, query, slots, onSlots }: { calendar: PublicCalendar; query: SearchQuery; slots: Slot[]; onSlots: (s: Slot[]) => void }) {
  const days = new Map(calendar.days.map(d => [d.date, d]));
  const wanted = query.date && days.get(query.date)?.available ? query.date : undefined;
  const firstOpen = calendar.days.find(d => d.available)?.date;
  const [selected, setSelected] = useState<string | undefined>(wanted ?? firstOpen);
  const [month, setMonth] = useState((selected ?? calendar.firstBookableDate).slice(0, 7));
  const day = selected ? days.get(selected) : undefined;
  const starts = day ? startOptions(day.windows) : [];
  const preset = day && query.date === day.date && starts.includes(query.start) ? query.start : starts[0] ?? '';
  const [pickedStart, setStart] = useState(preset);
  // 409 뒤 달력을 다시 읽어 가능 시간이 줄면 고른 시각이 목록에서 사라질 수 있다. 그때는 목록의 첫 값으로 본다.
  const start = starts.includes(pickedStart) ? pickedStart : starts[0] ?? '';
  const ends = start && day ? endOptions(day.windows, start) : [];
  const [pickedEnd, setEnd] = useState(query.date === day?.date && ends.includes(query.end) ? query.end : ends[0] ?? '');
  const end = ends.includes(pickedEnd) ? pickedEnd : ends[0] ?? '';
  const [error, setError] = useState('');
  const firstMonth = calendar.days[0]?.date.slice(0, 7) ?? month, lastMonth = calendar.lastVisibleDate.slice(0, 7);
  const { cells } = monthCells(month);

  function pick(date: string) {
    const d = days.get(date);
    if (!d?.available) return;
    setSelected(date); setError('');
    const s = startOptions(d.windows)[0] ?? '';
    setStart(s); setEnd(s ? endOptions(d.windows, s)[0] ?? '' : '');
  }
  function add() {
    try { onSlots(addSlot(slots, selected ?? '', start, end)); setError(''); }
    catch (problem) { setError((problem as Error).message); }
  }

  return <section aria-label="가능 일정" className="slot-picker">
    <h2>가능 일정</h2>
    <p className="hint">섭외 요청은 {dateLabel(calendar.firstBookableDate)}부터 {dateLabel(calendar.lastVisibleDate)}까지 보낼 수 있습니다.
      표시된 시간은 강사의 다른 일정과 이동 여유 시간을 뺀, 지금 요청할 수 있는 시간입니다.</p>
    <div className="month-bar">
      <button type="button" className="secondary" disabled={month <= firstMonth} onClick={() => setMonth(shiftMonth(month, -1))}>이전 달</button>
      <h3>{month.slice(0, 4)}년 {Number(month.slice(5))}월</h3>
      <button type="button" className="secondary" disabled={month >= lastMonth} onClick={() => setMonth(shiftMonth(month, 1))}>다음 달</button>
    </div>
    <div className="calendar-grid">
      {WEEKDAYS.map(w => <span key={w} className="weekday">{WEEKDAY_LABEL[w]}</span>)}
      {cells.map((date, i) => {
        if (!date) return <span key={'gap' + i} />;
        const d = days.get(date);
        const label = d?.available ? '가능' : '불가';
        return <button type="button" key={date} disabled={!d?.available} aria-pressed={date === selected}
          className={`day ${d?.available ? 'open' : 'off'}${date === selected ? ' selected' : ''}`}
          aria-label={`${dateLabel(date)} ${label}`} onClick={() => pick(date)}>
          <strong>{Number(date.slice(8))}</strong><small>{label}</small>
        </button>;
      })}
    </div>
    {day ? <div className="pick-time">
      <h3>{dateLabel(day.date)} 가능한 시간: {windowsText(day.windows)}</h3>
      <div className="inline-fields">
        <label>시작<select value={start} onChange={e => { const s = e.target.value; setStart(s); setEnd(endOptions(day.windows, s)[0] ?? ''); setError(''); }}>
          {starts.map(t => <option key={t} value={t}>{t}</option>)}
        </select></label>
        <label>종료<select value={end} onChange={e => { setEnd(e.target.value); setError(''); }}>
          {ends.map(t => <option key={t} value={t}>{t}</option>)}
        </select></label>
        <button type="button" disabled={slots.length >= MAX_SLOTS || !start || !end} onClick={add}>희망 일정에 추가</button>
      </div>
      {error && <p role="alert">{error}</p>}
    </div> : <p>지금 요청할 수 있는 날짜가 없습니다.</p>}
    <h3>고른 희망 일정 ({slots.length}/{MAX_SLOTS})</h3>
    {slots.length === 0 ? <p className="hint">날짜와 시간을 골라 "희망 일정에 추가"를 누르세요. 최대 {MAX_SLOTS}개, 위에서부터 1순위입니다.</p>
      : <ol className="chosen-slots">{slots.map((s, i) => <li key={s.startsAt}>
        {span(s.startsAt, s.endsAt)}
        <button type="button" className="secondary" disabled={i === 0} onClick={() => onSlots(moveSlot(slots, i, -1))} aria-label={`${i + 1}순위 위로`}>위로</button>
        <button type="button" className="secondary" disabled={i === slots.length - 1} onClick={() => onSlots(moveSlot(slots, i, 1))} aria-label={`${i + 1}순위 아래로`}>아래로</button>
        <button type="button" className="secondary" onClick={() => onSlots(slots.filter((_, j) => j !== i))} aria-label={`${i + 1}순위 빼기`}>빼기</button>
      </li>)}</ol>}
  </section>;
}

function emptyRequest(account: Account | null): RequestForm {
  return { orgName: '', contactName: account?.name ?? '', contactPhone: account?.phone ?? '', topic: '', requestNote: '', audience: '',
    expectedHeadcount: '', sido: '', sigungu: '', addressDetail: '', budget: '' };
}

function RequestSection({ instructor, account, slots, onSlots, onConflict }: {
  instructor: PublicProfile; account: Account | null; slots: Slot[]; onSlots: (s: Slot[]) => void; onConflict: () => void;
}) {
  const options = useOptions();
  const [form, setForm] = useState(() => emptyRequest(account));
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  if (!account) return <section className="request-form"><h2>섭외 요청서</h2>
    <p><a href="#/login">로그인</a>하면 이 강사에게 섭외 요청을 보낼 수 있습니다.</p></section>;
  if (account.id === instructor.userId) return <section className="request-form"><h2>섭외 요청서</h2>
    <p>본인에게는 섭외 요청을 보낼 수 없습니다.</p></section>;
  const set = (fields: Partial<RequestForm>) => setForm({ ...form, ...fields });
  const input = (key: keyof RequestForm, label: string, props: InputHTMLAttributes<HTMLInputElement> = {}) =>
    <label>{label}<input value={form[key]} onChange={e => set({ [key]: e.target.value })} {...props} /></label>;

  async function send() {
    if (busy) return;
    setBusy(true); setError(null);
    try {
      const created = await api<{ id: number }>('/booking-requests', requestInput(instructor.userId, form, slots));
      onSlots([]);
      location.hash = `/requests/${created.id}`;
    } catch (problem) {
      setError(problem);
      if ((problem as { status?: number }).status === 409) onConflict();   // 강사 일정이 바뀌었을 수 있어 달력을 다시 읽는다
    } finally { setBusy(false); }
  }

  return <form className="request-form" onSubmit={e => { e.preventDefault(); void send(); }}>
    <h2>섭외 요청서</h2>
    <p className="hint">강사는 응답 기한 안에 희망 일정 중 하나를 골라 수락하거나 거절합니다. 기한은 보낸 요청 화면에 표시됩니다. 응답 전까지 그 시간은 다른 섭외자도 요청할 수 있습니다.</p>
    <div className="inline-fields">
      {input('orgName', '기관·단체명', { maxLength: 100 })}
      {input('contactName', '담당자 이름', { maxLength: 50 })}
      {input('contactPhone', '담당자 연락처', { maxLength: 20, type: 'tel' })}
    </div>
    {input('topic', '강의 주제', { maxLength: 200 })}
    <label>요청 사항 (선택)<textarea value={form.requestNote} maxLength={2000} rows={3} onChange={e => set({ requestNote: e.target.value })} /></label>
    <div className="inline-fields">
      {input('audience', '교육 대상', { maxLength: 100 })}
      {input('expectedHeadcount', '예상 인원(명)', { inputMode: 'numeric' })}
      {input('budget', '예산(원, 선택)', { inputMode: 'numeric' })}
    </div>
    <fieldset><legend>강의 장소</legend><div className="inline-fields">
      <label>시/도<select value={form.sido} onChange={e => set({ sido: e.target.value })}>
        <option value="">시/도 선택</option>{options?.sido.map(s => <option key={s.code} value={s.code}>{s.label}</option>)}
      </select></label>
      {input('sigungu', '시/군/구', { maxLength: 30 })}
      {input('addressDetail', '상세 주소', { maxLength: 255 })}
    </div></fieldset>
    <p>희망 일정: {slots.length ? slots.map((s, i) => `${i + 1}순위 ${span(s.startsAt, s.endsAt)}`).join(' / ') : '아직 고르지 않았습니다.'}</p>
    <Problem error={error} />
    <button disabled={busy}>{busy ? '처리 중…' : '섭외 요청 보내기'}</button>
  </form>;
}

// ---------- 보낸 요청 ----------

export function SentList({ status }: { status: string }) {
  const [pages, setPages] = useState<SentPage[]>([]);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  async function load(before: number | null) {
    setBusy(true); setError('');
    try {
      const page = await api<SentPage>(`/me/booking-requests?${status ? `status=${status}&` : ''}${before ? `before=${before}` : ''}`);
      setPages(previous => before ? [...previous, page] : [page]);
    } catch (problem) { setError(errorMessage(problem)); }
    finally { setBusy(false); }
  }
  useEffect(() => { setPages([]); void load(null); }, [status]);
  const items = pages.flatMap(p => p.items);
  const next = pages.at(-1)?.nextCursor ?? null;
  return <section className="sent-requests">
    <h1>보낸 섭외 요청</h1>
    <div className="box-tabs" role="tablist">{STATUS_FILTERS.map(f =>
      <a key={f.status} role="tab" aria-selected={status === f.status} className={status === f.status ? 'tab active' : 'tab'}
        href={`#/requests${f.status ? '?status=' + f.status : ''}`}>{f.label}</a>)}</div>
    {error && <p role="alert">{error}</p>}
    {!error && pages.length === 0 && <p role="status">불러오는 중…</p>}
    {pages.length > 0 && items.length === 0 && <p>요청이 없습니다. <a href="#/">강사 찾기</a></p>}
    <ul className="request-list">{items.map(r => <li key={r.id}><a href={`#/requests/${r.id}`}>
      <span><strong>{r.instructorName}</strong> 강사 · {r.orgName} · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></span>
      <small>{r.slots.map(s => `${s.rank}순위 ${span(s.startsAt, s.endsAt)}`).join(' / ')}</small>
      {r.status === 'PENDING' && <small>강사 응답 기한 {when(r.responseDueAt)}까지</small>}
      {r.statusReason && <small className="reason">{r.statusReason}</small>}
    </a></li>)}</ul>
    {next && <button type="button" className="secondary" disabled={busy} onClick={() => load(next)}>더 보기</button>}
  </section>;
}

export function SentRequest({ id }: { id: number }) {
  const [refresh, setRefresh] = useState(0);
  const [problem, setProblem] = useState<unknown>(null);
  async function cancel(r: SentDetail) {
    if (!window.confirm(`${r.instructorName} 강사에게 보낸 요청을 취소할까요? 취소한 요청은 되돌릴 수 없습니다.`)) return;
    try { await api(`/me/booking-requests/${r.id}/cancel`, {}); setProblem(null); }   // 취소 사유 문구는 다시 읽은 상세의 statusReason 으로 보인다
    catch (error) { setProblem(error); }
    setRefresh(x => x + 1);
  }
  return <Resource<SentDetail> path={`/me/booking-requests/${id}`} refresh={refresh}>{r => <article className="request-detail">
    <p><a href="#/requests">보낸 요청 목록</a></p>
    <h1>{r.instructorName} 강사 · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></h1>
    <Problem error={problem} />
    {r.statusReason && <p className="reason" role="note">{r.statusReason}{r.declineNote ? ` — "${r.declineNote}"` : ''}</p>}
    {r.status === 'ACCEPTED' && r.booking && <section aria-label="확정 정보" className="confirmed">
      <h2>확정된 강의</h2>
      <p>{span(r.booking.startsAt, r.booking.endsAt)} · {BOOKING_STATUS[r.booking.status] ?? r.booking.status}</p>
      <p>장소: {r.sidoName} {r.sigungu} {r.addressDetail}</p>
      {r.instructorContact && <p>강사 연락처: {r.instructorContact.phone} · {r.instructorContact.email}</p>}
    </section>}
    {r.status === 'PENDING' && <section aria-label="응답 대기" className="respond">
      <p>강사 응답 기한: {when(r.responseDueAt)}까지. 기한이 지나면 자동으로 만료됩니다.</p>
      <button type="button" className="secondary" onClick={() => cancel(r)}>요청 취소</button>
    </section>}
    {CLOSED_STATUSES.includes(r.status) && <section aria-label="다른 강사 찾기" className="retry">
      <h2>다른 강사 찾기</h2>
      <p className="hint">같은 날짜·시간과 강의 장소 지역으로 지금 가능한 강사를 찾습니다.</p>
      <ul>{r.slots.map(s => <li key={s.id}><a href={retrySearch(r, s)}>{s.rank}순위 {span(s.startsAt, s.endsAt)}에 가능한 다른 강사 찾기</a></li>)}</ul>
    </section>}
    <h2>희망 일정</h2>
    <ul>{r.slots.map(s => <li key={s.id}>{s.rank}순위 {span(s.startsAt, s.endsAt)} · {SLOT_STATUS[s.status] ?? s.status}</li>)}</ul>
    <h2>요청 내용</h2>
    <dl>
      <dt>기관·단체</dt><dd>{r.orgName}</dd>
      <dt>담당자</dt><dd>{r.contactName} · {r.contactPhone}</dd>
      <dt>대상·인원</dt><dd>{r.audience} · {r.expectedHeadcount}명</dd>
      <dt>장소</dt><dd>{r.sidoName} {r.sigungu} {r.addressDetail}</dd>
      <dt>예산</dt><dd>{r.budget == null ? '미정' : r.budget.toLocaleString('ko-KR') + '원'}</dd>
      {r.requestNote && <><dt>요청 사항</dt><dd className="pre">{r.requestNote}</dd></>}
      <dt>보낸 시각</dt><dd>{when(r.createdAt)}</dd>
    </dl>
    <p><a href={`#/instructors/${r.instructorId}`}>강사 정보·일정 보기</a></p>
  </article>}</Resource>;
}
