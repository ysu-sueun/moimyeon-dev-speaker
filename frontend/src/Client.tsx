// 섭외자 화면: 강사 찾기(검색 화면 + 강사 대화상자: 프로필·가능 일정 달력·섭외 요청서), 보낸 요청 관리 (요구서 5-2, 5-3, 5-5, 6-2, 6-5).
// 결정 021: moimyeon-speaker-app 의 화면 구성(히어로 검색, 분야·직업 필터, 카드, 대화상자, 월간 달력)을 그대로 따르고, 희망 일정은 하나만 보낸다.
import { useEffect, useRef, useState } from 'react';
import type { InputHTMLAttributes } from 'react';
import { api, errorMessage } from './api.ts';
import { Problem, Resource } from './ui.tsx';
import type { Account } from './Host.tsx';
import { WEEKDAYS, WEEKDAY_LABEL, dateLabel, feeText, monthCells, shiftMonth, span, when } from './instructor.ts';
import type { Item, Window } from './instructor.ts';
import {
  CLOSED_STATUSES, EMPTY_QUERY, STATUS_FILTERS, addSlot, checkQuery, dayTimes, endOptions, queryString, requestInput, retrySearch,
  startOptions, toggle,
} from './client.ts';
import type { RequestForm, SearchQuery, Slot } from './client.ts';

type Options = { fields: Item[]; sido: Item[] };
type Facets = { jobs: { name: string; count: number }[]; fields: { code: string; label: string; tags: { tag: string; count: number }[] }[] };
type RegionView = { sido: string; sidoName: string; sigungu: string };
type Card = { userId: number; name: string; jobTitle: string | null; fields: Item[]; specialties: string[]; mainTopics: string;
  baseSidoName: string; baseSigungu: string | null; regions: RegionView[]; feeType: string; feeAmount: number | null; windows: Window[] | null };
type SearchPage = { items: Card[]; nextCursor: number | null; date: string | null; dateBookable: boolean | null };
type PublicProfile = Omit<Card, 'windows' | 'specialties'> & { intro: string; careerSummary: string; lectureHistory: string | null;
  specialties: { field: string; fieldLabel: string; tag: string }[] };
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
const regionText = (regions: RegionView[]) => regions.map(r => r.sigungu === '*' ? `${r.sidoName} 전체` : `${r.sidoName} ${r.sigungu}`).join(' · ');
const windowsText = (windows: Window[]) => windows.map(w => `${w.start}~${w.end}`).join(', ');
/** 희망 일정이 하나면 순위를 붙이지 않는다(결정 021). 설정을 되돌려 여러 개가 오면 순위를 붙인다. */
const slotsText = (slots: { rank: number; startsAt: string; endsAt: string }[]) =>
  slots.length === 1 ? span(slots[0].startsAt, slots[0].endsAt) : slots.map(s => `${s.rank}순위 ${span(s.startsAt, s.endsAt)}`).join(' / ');

function useOptions() {
  const [options, setOptions] = useState<Options>();
  useEffect(() => { api<Options>('/instructors/options').then(setOptions, () => setOptions({ fields: [], sido: [] })); }, []);
  return options;
}

function Portrait({ name }: { name: string }) {
  return <div className="portrait" role="img" aria-label={`${name} 프로필 이미지 준비 중`}><span>{name.slice(0, 1)}</span></div>;
}

// ---------- 강사 찾기 ----------

export function SearchPage({ query, detailId, account }: { query: SearchQuery; detailId: number | null; account: Account | null }) {
  const options = useOptions();
  const [facets, setFacets] = useState<Facets>();
  useEffect(() => { api<Facets>('/instructors/facets').then(setFacets, () => setFacets({ jobs: [], fields: [] })); }, []);
  const [draft, setDraft] = useState(query);
  const [formError, setFormError] = useState('');
  const [note, setNote] = useState('');
  const key = queryString(query);
  useEffect(() => setDraft(query), [key]); // 주소의 조건이 바뀔 때만 입력칸을 맞춘다
  const times = dayTimes();

  function go(next: SearchQuery) {
    const problem = checkQuery(next);
    setFormError(problem ?? '');
    if (problem) return false;
    location.hash = '/?' + queryString(next);
    return true;
  }
  function submit() {
    if (go({ ...query, q: draft.q.trim(), date: draft.date, start: draft.start, end: draft.end }))
      requestAnimationFrame(() => document.getElementById('speakers')?.scrollIntoView());
  }
  function reset() { setDraft(EMPTY_QUERY); setFormError(''); location.hash = '/'; }

  return <>
    <main id="home">
      <section className="hero"><div className="frame hero-inner">
        <div className="intro"><p className="kicker">기업 교육 · 학교 특강 · 공개 강연</p>
          <h1>일정을 먼저 보고,<br /> <em>강사를 섭외하세요.</em></h1>
          <p>강의 분야와 출강 가능 일정을 한 번에 확인하고<br /> 원하시는 시간으로 섭외를 요청하세요.</p>
        </div>
        <form className="finder" onSubmit={e => { e.preventDefault(); submit(); }}>
          <label>강사명 또는 강의 주제<input type="search" value={draft.q} maxLength={50} placeholder="예: 리더십, 생성형 AI"
            onChange={e => { setFormError(''); setDraft({ ...draft, q: e.target.value }); }} /></label>
          <label>희망 출강일<input type="date" value={draft.date}
            onChange={e => { setFormError(''); setDraft({ ...draft, date: e.target.value, ...(e.target.value ? {} : { start: '', end: '' }) }); }} /></label>
          <button className="primary">강사 검색</button>
          <details open={Boolean(draft.start || draft.end) || undefined}><summary>희망 시간으로도 검색</summary>
            <div className="time-fields">
              <label>희망 시작 시간<select value={draft.start} onChange={e => { setFormError(''); setDraft({ ...draft, start: e.target.value }); }}>
                <option value="">시간 무관</option>{times.map(t => <option key={t} value={t}>{t}</option>)}
              </select></label>
              <label>희망 종료 시간<select value={draft.end} onChange={e => { setFormError(''); setDraft({ ...draft, end: e.target.value }); }}>
                <option value="">시간 무관</option>{times.slice(1).concat('23:59').map(t => <option key={t} value={t}>{t}</option>)}
              </select></label>
            </div>
          </details>
          <p className="status error" role="status">{formError}</p>
        </form>
      </div></section>

      <section className="frame directory" id="speakers">
        <div className="section-head">
          <div><h2>강사 찾기</h2><p id="result-note" aria-live="polite">{note}</p></div>
          <div className="filters">
            <label className="region"><span>강의 분야</span><select value={query.field} onChange={e => go({ ...query, field: e.target.value })}>
              <option value="">전체 분야</option>{options?.fields.map(f => <option key={f.code} value={f.code}>{f.label}</option>)}
            </select></label>
            <label className="region"><span>출강 지역</span><select value={query.sido} onChange={e => go({ ...query, sido: e.target.value, sigungu: '' })}>
              <option value="">전체 지역</option>{options?.sido.map(s => <option key={s.code} value={s.code}>{s.label}</option>)}
            </select></label>
            {query.sido && <label className="region"><span>시/군/구</span><input key={key} defaultValue={query.sigungu} maxLength={30} placeholder="예: 중구 (Enter)"
              onKeyDown={e => { if (e.key === 'Enter') go({ ...query, sigungu: e.currentTarget.value.trim() }); }}
              onBlur={e => { if (e.target.value.trim() !== query.sigungu) go({ ...query, sigungu: e.target.value.trim() }); }} /></label>}
          </div>
        </div>
        <div className="topics" aria-label="검색 필터">
          {facets && facets.fields.length > 0 && <details open><summary>세부 분야</summary><div className="filter-grid">
            {facets.fields.map(f => <fieldset key={f.code}><legend>{f.label}</legend>{f.tags.map(t =>
              <label key={t.tag} className="filter-choice"><input type="checkbox" checked={query.tags.includes(t.tag)}
                onChange={e => go(toggle(query, 'tags', t.tag, e.target.checked))} />{t.tag}</label>)}
            </fieldset>)}
          </div></details>}
          {facets && facets.jobs.length > 0 && <details open={query.jobs.length > 0 || undefined}><summary>강사 직업·활동</summary><div className="job-grid">
            {facets.jobs.map(j => <label key={j.name} className="filter-choice"><input type="checkbox" checked={query.jobs.includes(j.name)}
              onChange={e => go(toggle(query, 'jobs', j.name, e.target.checked))} />{j.name}</label>)}
          </div></details>}
          <button className="secondary" type="button" onClick={reset}>검색 조건 초기화</button>
        </div>
        <SearchResults key={key} query={query} onNote={setNote} onReset={reset} />
      </section>
    </main>
    {detailId != null && <InstructorDialog key={detailId} id={detailId} query={query} account={account} />}
  </>;
}

function SearchResults({ query, onNote, onReset }: { query: SearchQuery; onNote: (note: string) => void; onReset: () => void }) {
  const [pages, setPages] = useState<SearchPage[]>([]);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  const qs = queryString(query);
  async function load(after: number | null) {
    setBusy(true); setError(null);
    try {
      const page = await api<SearchPage>(`/instructors?${qs}${after ? `${qs ? '&' : ''}after=${after}` : ''}`);
      setPages(previous => after ? [...previous, page] : [page]);
    } catch (problem) { setError(problem); }
    finally { setBusy(false); }
  }
  useEffect(() => { void load(null); }, []);
  const items = pages.flatMap(p => p.items);
  const next = pages.at(-1)?.nextCursor ?? null;
  const first = pages[0];
  const time = query.start ? ` ${query.start}~${query.end}` : '';
  useEffect(() => {
    if (!first) { onNote(error ? '' : '불러오는 중…'); return; }
    onNote(first.dateBookable === false ? '' : `${items.length}명${next ? ' 이상' : ''}의 강사${query.date ? ` · ${dateLabel(query.date)}${time} 요청 가능` : ''}`);
  }, [pages, error]);
  if (error && !pages.length) return <Problem error={error} />;
  if (!first) return <p role="status">불러오는 중…</p>;
  return <section aria-label="검색 결과" className="search-results">
    {first.dateBookable === false && <p className="warning" role="status">{dateLabel(query.date)}은(는) 섭외 요청을 보낼 수 없는 날짜입니다(요청 마감이 지났거나 아직 공개되지 않은 날짜). 다른 날짜를 고르세요.</p>}
    <div className="cards instructor-cards">
      {items.map(c => <article className="card" key={c.userId}>
        <div className="card-head"><Portrait name={c.name} /><div><h3>{c.name}</h3><span className="role">{c.jobTitle ?? c.fields.map(f => f.label).join(' · ')}</span></div></div>
        <div className="tags">{[...new Set([...c.fields.map(f => f.label), ...(c.specialties ?? [])])].map(t => <span key={t}>{t}</span>)}</div>
        <p className="card-copy">{c.mainTopics}</p>
        <p className="area">{regionText(c.regions)} · 강의료 {feeText(c.feeType, c.feeAmount)}</p>
        {c.windows && <p className="slot-note available">{query.start ? `${query.start}~${query.end} 요청 가능` : `요청 가능 ${windowsText(c.windows)}`}</p>}
        <a className="secondary" href={`#/instructors/${c.userId}${qs ? '?' + qs : ''}`}>프로필·일정 보기</a>
      </article>)}
      {items.length === 0 && first.dateBookable !== false && <div className="empty">
        <p>조건에 맞는 강사가 없습니다. 날짜나 시간대, 필터를 바꿔 보세요.</p>
        <button className="secondary" type="button" onClick={onReset}>검색 조건 초기화</button>
      </div>}
    </div>
    <Problem error={error} />
    {next && <button type="button" className="secondary more" disabled={busy} onClick={() => load(next)}>{busy ? '불러오는 중…' : '더 보기'}</button>}
  </section>;
}

// ---------- 강사 대화상자 (프로필 · 가능 일정 · 섭외 요청서) ----------

function InstructorDialog({ id, query, account }: { id: number; query: SearchQuery; account: Account | null }) {
  const ref = useRef<HTMLDialogElement>(null);
  const [refresh, setRefresh] = useState(0);
  const [slot, setSlot] = useState<Slot | null>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    // 닫기 버튼·Esc 로 닫으면 검색 조건을 그대로 둔 목록 주소로 돌아간다.
    const back = () => { if (location.hash.startsWith('#/instructors/')) location.hash = '/?' + queryString(query); };
    dialog.addEventListener('close', back);
    return () => dialog.removeEventListener('close', back);
  }, []);
  const close = <form method="dialog"><button className="secondary">닫기</button></form>;
  return <dialog ref={ref} aria-labelledby="dialog-title">
    <Resource<PublicProfile> path={`/instructors/${id}`} fallback={children =>
      <><header className="panel-head"><div><h2 id="dialog-title">강사 정보</h2></div>{close}</header><div className="panel-body">{children}</div></>}>{p => <>
      <header className="panel-head">
        <div><h2 id="dialog-title">{p.name}</h2><p className="muted">{[p.jobTitle, regionText(p.regions)].filter(Boolean).join(' · ')}</p></div>
        {close}
      </header>
      <div className="panel-body">
        <section className="profile"><Portrait name={p.name} /><div>
          <p className="pre">{p.intro}</p>
          <dl>
            <dt>약력</dt><dd className="pre">{p.careerSummary}</dd>
            <dt>대표 강의</dt><dd>{p.mainTopics}</dd>
            {p.lectureHistory && <><dt>출강 사례</dt><dd className="pre">{p.lectureHistory}</dd></>}
            <dt>강의 분야</dt><dd>{p.fields.map(f => f.label).join(', ')}</dd>
            {(p.specialties ?? []).length > 0 && <><dt>세부 분야</dt><dd>{p.specialties.map(s => s.tag).join(', ')}</dd></>}
            <dt>활동 지역</dt><dd>{p.baseSidoName}{p.baseSigungu ? ' ' + p.baseSigungu : ''}</dd>
            <dt>강의료</dt><dd>{feeText(p.feeType, p.feeAmount)}</dd>
            <dt>연락처</dt><dd className="muted">섭외가 확정되면 보입니다.</dd>
          </dl>
        </div></section>
        <Resource<PublicCalendar> path={`/instructors/${id}/calendar`} refresh={refresh}>{calendar =>
          <TimePicker calendar={calendar} query={query} onSlot={setSlot} />}</Resource>
        <RequestSection instructor={p} account={account} slot={slot} query={query} onConflict={() => setRefresh(r => r + 1)} />
      </div>
    </>}</Resource>
  </dialog>;
}

/** 달력에서 날짜를 고르고, 그날 요청 가능한 시간 안에서 30분 단위로 시작·종료를 고른다(결정 018 C). 고른 결과가 희망 일정 하나다. */
function TimePicker({ calendar, query, onSlot }: { calendar: PublicCalendar; query: SearchQuery; onSlot: (s: Slot | null) => void }) {
  const days = new Map(calendar.days.map(d => [d.date, d]));
  const wanted = query.date && days.get(query.date)?.available ? query.date : undefined;
  const firstOpen = calendar.days.find(d => d.available)?.date;
  const [selected, setSelected] = useState<string | undefined>(wanted ?? firstOpen);
  const [month, setMonth] = useState((selected ?? calendar.firstBookableDate).slice(0, 7));
  const day = selected ? days.get(selected) : undefined;
  const starts = day?.available ? startOptions(day.windows) : [];
  const preset = day && query.date === day.date && starts.includes(query.start) ? query.start : starts[0] ?? '';
  const [pickedStart, setStart] = useState(preset);
  // 409 뒤 달력을 다시 읽어 가능 시간이 줄면 고른 시각이 목록에서 사라질 수 있다. 그때는 목록의 첫 값으로 본다.
  const start = starts.includes(pickedStart) ? pickedStart : starts[0] ?? '';
  const ends = start && day ? endOptions(day.windows, start) : [];
  const [pickedEnd, setEnd] = useState(query.date === day?.date && ends.includes(query.end) ? query.end : ends[0] ?? '');
  const end = ends.includes(pickedEnd) ? pickedEnd : ends[0] ?? '';
  const firstMonth = calendar.days[0]?.date.slice(0, 7) ?? month, lastMonth = calendar.lastVisibleDate.slice(0, 7);
  const { cells } = monthCells(month);

  useEffect(() => {
    try { onSlot(day && start && end ? addSlot([], day.date, start, end)[0] : null); }
    catch { onSlot(null); }
  }, [day?.date, start, end]);

  function pick(date: string) {
    const d = days.get(date);
    if (!d?.available) return;
    setSelected(date);
    const s = startOptions(d.windows)[0] ?? '';
    setStart(s); setEnd(s ? endOptions(d.windows, s)[0] ?? '' : '');
  }

  return <section aria-label="출강 가능 일정">
    <h3>출강 가능 일정</h3>
    <p className="muted">한국 시각 · 섭외 요청은 {dateLabel(calendar.firstBookableDate)}부터 {dateLabel(calendar.lastVisibleDate)}까지 보낼 수 있습니다.
      표시된 시간은 강사의 다른 일정과 앞뒤 이동 여유 시간을 뺀, 지금 요청할 수 있는 시간입니다.</p>
    <section className="calendar" aria-label="월간 출강 캘린더">
      <div className="calendar-nav">
        <button type="button" className="secondary" disabled={month <= firstMonth} onClick={() => setMonth(shiftMonth(month, -1))}>이전 달</button>
        <strong aria-live="polite">{month.slice(0, 4)}년 {Number(month.slice(5))}월</strong>
        <button type="button" className="secondary" disabled={month >= lastMonth} onClick={() => setMonth(shiftMonth(month, 1))}>다음 달</button>
      </div>
      <div className="calendar-grid">
        {WEEKDAYS.map(w => <span key={w} className="weekday">{WEEKDAY_LABEL[w]}</span>)}
        {cells.map((date, i) => {
          if (!date) return <span key={'gap' + i} aria-hidden="true" />;
          const d = days.get(date);
          const kind = d?.available ? 'open' : d ? 'none' : 'past';
          return <button type="button" key={date} disabled={!d?.available} aria-pressed={date === selected}
            className={`calendar-day ${kind}`} aria-label={`${dateLabel(date)} ${d?.available ? '가능' : '불가'}`} onClick={() => pick(date)}>
            <b>{Number(date.slice(8))}</b><small>{d?.available ? '요청 가능' : ''}</small>
          </button>;
        })}
      </div>
      <div className="calendar-legend"><span><i className="open" />요청 가능</span><span><i className="none" />요청 불가</span></div>
    </section>
    {day?.available ? <div className="pick-time">
      <h3>{dateLabel(day.date)} 요청 가능 시간: {windowsText(day.windows)}</h3>
      <div className="time-fields">
        <label>희망 시작 시간<select value={start} onChange={e => { const s = e.target.value; setStart(s); setEnd(endOptions(day.windows, s)[0] ?? ''); }}>
          {starts.map(t => <option key={t} value={t}>{t}</option>)}
        </select></label>
        <label>희망 종료 시간<select value={end} onChange={e => setEnd(e.target.value)}>
          {ends.map(t => <option key={t} value={t}>{t}</option>)}
        </select></label>
      </div>
    </div> : <p className="muted">{firstOpen ? '달력에서 요청 가능한 날짜를 누르세요.' : '지금 요청할 수 있는 날짜가 없습니다.'}</p>}
  </section>;
}

function emptyRequest(account: Account | null, query: SearchQuery): RequestForm {
  return { orgName: '', contactName: account?.name ?? '', contactPhone: account?.phone ?? '', topic: '', requestNote: '', audience: '',
    expectedHeadcount: '', sido: query.sido, sigungu: query.sigungu, addressDetail: '', budget: '' };
}

function RequestSection({ instructor, account, slot, query, onConflict }: {
  instructor: PublicProfile; account: Account | null; slot: Slot | null; query: SearchQuery; onConflict: () => void;
}) {
  const options = useOptions();
  const [form, setForm] = useState(() => emptyRequest(account, query));
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);
  if (!account) return <section className="request-form"><h3>섭외 요청</h3>
    <p className="muted"><a className="secondary" href="#/login">로그인</a> 하면 이 강사에게 섭외 요청을 보낼 수 있습니다.</p></section>;
  if (account.id === instructor.userId) return <section className="request-form"><h3>섭외 요청</h3>
    <p className="muted">본인에게는 섭외 요청을 보낼 수 없습니다.</p></section>;
  const set = (fields: Partial<RequestForm>) => setForm({ ...form, ...fields });
  const input = (key: keyof RequestForm, label: string, props: InputHTMLAttributes<HTMLInputElement> = {}) =>
    <label className={props.className}>{label}<input value={form[key]} onChange={e => set({ [key]: e.target.value })} {...props} className={undefined} /></label>;

  async function send() {
    if (busy) return;
    setBusy(true); setError(null);
    try {
      const created = await api<{ id: number }>('/booking-requests', requestInput(instructor.userId, form, slot ? [slot] : []));
      location.hash = `/requests/${created.id}`;
    } catch (problem) {
      setError(problem);
      if ((problem as { status?: number }).status === 409) onConflict();   // 강사 일정이 바뀌었을 수 있어 달력을 다시 읽는다
    } finally { setBusy(false); }
  }

  return <form className="request-form" onSubmit={e => { e.preventDefault(); void send(); }}>
    <h3>섭외 요청</h3>
    <p className="muted">강사는 응답 기한 안에 수락하거나 거절합니다. 응답 전까지 그 시간은 다른 섭외자도 요청할 수 있고, 다른 요청이 먼저 확정되면 이 요청은 자동 마감됩니다.</p>
    <p><b>희망 일정</b> {slot ? <span className="slot-chip">{span(slot.startsAt, slot.endsAt)}</span> : <span className="muted">위 달력에서 날짜와 시간을 고르세요.</span>}</p>
    <div className="form-grid">
      {input('topic', '강의 주제', { maxLength: 200, className: 'wide' })}
      {input('orgName', '기관·단체명', { maxLength: 100 })}
      {input('audience', '교육 대상', { maxLength: 100 })}
      {input('contactName', '담당자 이름', { maxLength: 50 })}
      {input('contactPhone', '담당자 연락처', { maxLength: 20, type: 'tel' })}
      {input('expectedHeadcount', '예상 인원(명)', { inputMode: 'numeric' })}
      {input('budget', '예산(원, 선택)', { inputMode: 'numeric' })}
    </div>
    <fieldset><legend>강의 장소</legend><div className="form-grid">
      <label>시/도<select value={form.sido} onChange={e => set({ sido: e.target.value })}>
        <option value="">시/도 선택</option>{options?.sido.map(s => <option key={s.code} value={s.code}>{s.label}</option>)}
      </select></label>
      {input('sigungu', '시/군/구', { maxLength: 30 })}
      {input('addressDetail', '상세 주소', { maxLength: 255, className: 'wide' })}
    </div></fieldset>
    <label>강의 대상과 목적, 요청 사항 (선택)<textarea value={form.requestNote} maxLength={2000} rows={3} onChange={e => set({ requestNote: e.target.value })} /></label>
    <Problem error={error} />
    <button className="primary" disabled={busy}>{busy ? '처리 중…' : '섭외 요청 보내기'}</button>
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
  return <section>
    <div className="page-head">
      <div><h1>보낸 섭외 요청</h1><p>강사가 응답 기한 안에 수락하면 확정되고, 강사 연락처가 보입니다.</p></div>
      <a className="primary" href="#/">강사 찾기</a>
    </div>
    <div className="pills" role="tablist">{STATUS_FILTERS.map(f =>
      <a key={f.status} role="tab" aria-selected={status === f.status} href={`#/requests${f.status ? '?status=' + f.status : ''}`}>{f.label}</a>)}</div>
    {error && <p role="alert" className="problem">{error}</p>}
    {!error && pages.length === 0 && <p role="status">불러오는 중…</p>}
    {pages.length > 0 && items.length === 0 && <p className="empty-note">요청이 없습니다. <a className="secondary" href="#/">강사 찾기</a></p>}
    <ul className="list request-list">{items.map(r => <li key={r.id}><a href={`#/requests/${r.id}`}>
      <span><strong>{r.instructorName}</strong> 강사 · {r.orgName} · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></span>
      <small>{slotsText(r.slots)}</small>
      {r.status === 'PENDING' && <small>강사 응답 기한 {when(r.responseDueAt)}까지</small>}
      {r.statusReason && <small className="reason">{r.statusReason}</small>}
    </a></li>)}</ul>
    {next && <button type="button" className="secondary more" disabled={busy} onClick={() => load(next)}>더 보기</button>}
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
    <a className="back" href="#/requests">← 보낸 요청 목록</a>
    <div className="page-head"><div><h1>{r.instructorName} 강사 · {r.topic} <span className={`badge ${r.status}`}>{r.statusLabel}</span></h1>
      <p>{r.orgName} · 보낸 시각 {when(r.createdAt)}</p></div>
      <a className="secondary" href={`#/instructors/${r.instructorId}`}>강사 정보·일정 보기</a></div>
    <Problem error={problem} />
    {r.statusReason && <p className="reason panel" role="note">{r.statusReason}{r.declineNote ? ` — "${r.declineNote}"` : ''}</p>}
    {r.status === 'ACCEPTED' && r.booking && <section aria-label="확정 정보" className="panel">
      <h2>확정된 강의</h2>
      <p><span className="slot-chip">{span(r.booking.startsAt, r.booking.endsAt)}</span> {BOOKING_STATUS[r.booking.status] ?? r.booking.status}</p>
      <dl>
        <dt>장소</dt><dd>{r.sidoName} {r.sigungu} {r.addressDetail}</dd>
        {r.instructorContact && <><dt>강사 연락처</dt><dd>{r.instructorContact.phone} · {r.instructorContact.email}</dd></>}
      </dl>
    </section>}
    {r.status === 'PENDING' && <section aria-label="응답 대기" className="panel">
      <h2>강사 응답을 기다리는 중</h2>
      <p>강사 응답 기한: {when(r.responseDueAt)}까지. 기한이 지나면 자동으로 만료됩니다.</p>
      <p><button type="button" className="secondary" onClick={() => cancel(r)}>요청 취소</button></p>
    </section>}
    {CLOSED_STATUSES.includes(r.status) && <section aria-label="다른 강사 찾기" className="panel">
      <h2>다른 강사 찾기</h2>
      <p className="hint">같은 날짜·시간과 강의 장소 지역으로 지금 가능한 강사를 찾습니다.</p>
      <ul className="record-list">{r.slots.map(s => <li key={s.id}><a className="secondary" href={retrySearch(r, s)}>
        {r.slots.length > 1 ? `${s.rank}순위 ` : ''}{span(s.startsAt, s.endsAt)}에 가능한 다른 강사 찾기</a></li>)}</ul>
    </section>}
    <section className="panel">
      <h2>요청 내용</h2>
      <dl>
        <dt>희망 일정</dt><dd>{r.slots.map(s => <div key={s.id}>{r.slots.length > 1 ? `${s.rank}순위 ` : ''}{span(s.startsAt, s.endsAt)} · {SLOT_STATUS[s.status] ?? s.status}</div>)}</dd>
        <dt>기관·단체</dt><dd>{r.orgName}</dd>
        <dt>담당자</dt><dd>{r.contactName} · {r.contactPhone}</dd>
        <dt>대상·인원</dt><dd>{r.audience} · {r.expectedHeadcount}명</dd>
        <dt>장소</dt><dd>{r.sidoName} {r.sigungu} {r.addressDetail}</dd>
        <dt>예산</dt><dd>{r.budget == null ? '미정' : r.budget.toLocaleString('ko-KR') + '원'}</dd>
        {r.requestNote && <><dt>요청 사항</dt><dd className="pre">{r.requestNote}</dd></>}
        <dt>보낸 시각</dt><dd>{when(r.createdAt)}</dd>
      </dl>
    </section>
  </article>}</Resource>;
}
