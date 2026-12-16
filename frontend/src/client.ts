// 7b 섭외자 화면의 계산·검증 (React 없이 테스트). 서버가 최종 판단하고, 여기서는 고를 수 있는 것만 보여 주고 흔한 실수를 막는다.
import { calendarDate } from './schedule.ts';
import type { Window } from './instructor.ts';

/** 희망 일정 수. 결정 021 D: speaker-app 문의 양식처럼 하나만 보낸다(서버 moimyeon.booking.max-preferred-slots=1). */
export const MAX_SLOTS = 1;
export const STEP_MINUTES = 30;
export const MAX_KEYWORD = 50;

// ---------- 검색 조건 (주소창의 #/?field=…&date=… 에 그대로 담아 "다른 강사 찾기"와 새로고침에 쓴다) ----------

/** jobs·tags 는 여러 개(주소에서는 같은 이름을 반복). 결정 021 L. */
export type SearchQuery = { q: string; field: string; sido: string; sigungu: string; date: string; start: string; end: string;
  jobs: string[]; tags: string[] };
export const EMPTY_QUERY: SearchQuery = { q: '', field: '', sido: '', sigungu: '', date: '', start: '', end: '', jobs: [], tags: [] };
const TEXT_KEYS = ['q', 'field', 'sido', 'sigungu', 'date', 'start', 'end'] as const;
const LIST_KEYS = ['jobs', 'tags'] as const;

export function parseQuery(search: string): SearchQuery {
  const params = new URLSearchParams(search);
  const q: SearchQuery = { ...EMPTY_QUERY, jobs: [], tags: [] };
  for (const key of TEXT_KEYS) q[key] = (params.get(key) ?? '').trim();
  for (const key of LIST_KEYS) q[key] = [...new Set(params.getAll(key).map(v => v.trim()).filter(Boolean))];
  return q;
}

/** 빈 값은 빼고 정해진 순서로. 결과가 같으면 주소도 같다(목록은 정렬). */
export function queryString(q: Partial<SearchQuery>) {
  const params = new URLSearchParams();
  for (const key of TEXT_KEYS) if (q[key]) params.set(key, q[key] as string);
  for (const key of LIST_KEYS) for (const v of [...(q[key] ?? [])].sort()) params.append(key, v);
  return params.toString();
}

/** 목록 값 하나를 넣거나 뺀 새 조건. */
export function toggle(q: SearchQuery, key: 'jobs' | 'tags', value: string, on: boolean): SearchQuery {
  const rest = q[key].filter(v => v !== value);
  return { ...q, [key]: on ? [...rest, value] : rest };
}

/** 서버(InstructorSearch.validate)와 같은 순서로 검사. 문제가 없으면 null. */
export function checkQuery(q: SearchQuery): string | null {
  if (q.q.length > MAX_KEYWORD) return `검색어는 ${MAX_KEYWORD}자까지 입력할 수 있습니다.`;
  if (q.sigungu && !q.sido) return '시/군/구를 고르려면 시/도를 먼저 고르세요.';
  if (Boolean(q.start) !== Boolean(q.end)) return '시작·종료 시각을 함께 고르세요.';
  if (q.start && !q.date) return '시간대를 고르려면 날짜를 먼저 고르세요.';
  if (q.start && q.end <= q.start) return '같은 날의 시작·종료 시각을 순서대로 고르세요.';
  if (q.date) try { calendarDate(q.date); } catch { return '날짜를 확인하세요.'; }
  return null;
}

// ---------- 시간 고르기 ----------

const toMinutes = (hhmm: string) => Number(hhmm.slice(0, 2)) * 60 + Number(hhmm.slice(3, 5));
const toTime = (minutes: number) => `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;

/** 하루 종일 30분 간격 시각(검색 필터용). "00:00" ~ "23:30". */
export function dayTimes(step = STEP_MINUTES) {
  return Array.from({ length: (24 * 60) / step }, (_, i) => toTime(i * step));
}

const endOf = (w: Window) => (w.end === '24:00' ? 24 * 60 : toMinutes(w.end));

/**
 * 시작 시각 후보: 고를 수 있는 시간(windows) 안에서 창의 시작 시각과 그 뒤 30분 간격 시각 중, 뒤로 30분 이상 남는 것.
 * 창이 30분 단위가 아니어도(예: 09:10~) 창의 시작 시각은 후보에 들어간다.
 */
export function startOptions(windows: Window[], step = STEP_MINUTES) {
  const out: string[] = [];
  for (const w of windows) {
    const lo = toMinutes(w.start), hi = endOf(w);
    if (lo + step <= hi) out.push(toTime(lo));
    for (let m = (Math.floor(lo / step) + 1) * step; m + step <= hi; m += step) out.push(toTime(m));
  }
  return [...new Set(out)];
}

/** 종료 시각 후보: start 가 들어 있는 창 안에서 start 보다 30분 이상 뒤인 30분 간격 시각, 그리고 창의 끝 시각. */
export function endOptions(windows: Window[], start: string, step = STEP_MINUTES) {
  const s = toMinutes(start);
  const w = windows.find(x => toMinutes(x.start) <= s && s < endOf(x));
  if (!w) return [];
  const out: string[] = [];
  for (let m = (Math.floor(s / step) + 1) * step; m < endOf(w); m += step) if (m - s >= step) out.push(toTime(m));
  out.push(w.end);
  return out;
}

/** 고른 구간이 그 날 고를 수 있는 시간 안에 통째로 들어가는지. */
export function fitsWindows(windows: Window[], start: string, end: string) {
  return windows.some(w => w.start <= start && end <= w.end);
}

// ---------- 희망 일정 ----------

export type Slot = { startsAt: string; endsAt: string };

/** 순위대로 추가. 서버와 같은 규칙: 최대 max개(지금 화면은 1개, 결정 021), 서로 겹치면 안 됨(맞닿으면 허용). */
export function addSlot(slots: Slot[], date: string, start: string, end: string, max = MAX_SLOTS): Slot[] {
  if (!date || !start || !end) throw new Error('날짜와 시작·종료 시각을 고르세요.');
  if (end <= start) throw new Error('종료 시각은 시작 시각보다 늦어야 합니다.');
  if (slots.length >= max) throw new Error(`희망 일정은 ${max}개까지 고를 수 있습니다.`);
  const next = { startsAt: `${date}T${start}`, endsAt: `${date}T${end}` };
  const clash = slots.findIndex(s => s.startsAt < next.endsAt && next.startsAt < s.endsAt);
  if (clash >= 0) throw new Error(`${clash + 1}순위 희망 일정과 겹칩니다.`);
  return [...slots, next];
}

export function moveSlot(slots: Slot[], index: number, by: -1 | 1): Slot[] {
  const to = index + by;
  if (to < 0 || to >= slots.length) return slots;
  const next = [...slots];
  [next[index], next[to]] = [next[to], next[index]];
  return next;
}

// ---------- 섭외 요청서 ----------

export type RequestForm = {
  orgName: string; contactName: string; contactPhone: string; topic: string; requestNote: string; audience: string;
  expectedHeadcount: string; sido: string; sigungu: string; addressDetail: string; budget: string;
};

const text = (value: string, max: number, label: string) => {
  const v = value.trim();
  if (!v) throw new Error(`${label}을(를) 입력하세요.`);
  if (v.length > max) throw new Error(`${label}은(는) ${max}자까지 입력할 수 있습니다.`);
  return v;
};

/** 화면 입력 → POST /api/booking-requests 본문. 서버(BookingRequests.validate)와 같은 기준으로 먼저 막는다. */
export function requestInput(instructorId: number, f: RequestForm, slots: Slot[]) {
  const orgName = text(f.orgName, 100, '기관·단체명');
  const contactName = text(f.contactName, 50, '담당자 이름');
  const contactPhone = text(f.contactPhone, 20, '담당자 연락처');
  if (!/^[+0-9() -]{7,20}$/.test(contactPhone)) throw new Error('담당자 연락처 형식을 확인하세요.');
  const topic = text(f.topic, 200, '강의 주제');
  const requestNote = f.requestNote.trim() || null;
  if (requestNote && requestNote.length > 2000) throw new Error('요청 사항은 2000자까지 입력할 수 있습니다.');
  const audience = text(f.audience, 100, '교육 대상');
  const expectedHeadcount = Number(f.expectedHeadcount);
  if (!Number.isInteger(expectedHeadcount) || expectedHeadcount < 1 || expectedHeadcount > 100_000) throw new Error('예상 인원을 1명 이상으로 입력하세요.');
  if (!f.sido) throw new Error('강의 장소의 시/도를 고르세요.');
  const sigungu = text(f.sigungu, 30, '강의 장소의 시/군/구');
  const addressDetail = text(f.addressDetail, 255, '상세 주소');
  let budget: number | null = null;
  if (f.budget.trim()) {
    budget = Number(f.budget);
    if (!Number.isInteger(budget) || budget < 0) throw new Error('예산은 0원 이상 정수로 입력하세요.');
  }
  if (!slots.length) throw new Error('희망 일정(날짜와 시간)을 고르세요.');
  return { instructorId, orgName, contactName, contactPhone, topic, requestNote, audience, expectedHeadcount,
    sido: f.sido, sigungu, addressDetail, budget, slots };
}

// ---------- 보낸 요청 ----------

/** 안 된 요청(거절·만료·자동 마감·취소)에서 "같은 조건으로 다른 강사 찾기": 희망 일정의 날짜·시간과 강의 장소 지역. */
export function retrySearch(request: { sido: string; sigungu: string }, slot: { startsAt: string; endsAt: string }) {
  return '#/?' + queryString({ sido: request.sido, sigungu: request.sigungu, date: slot.startsAt.slice(0, 10),
    start: slot.startsAt.slice(11, 16), end: slot.endsAt.slice(11, 16) });
}

export const CLOSED_STATUSES = ['DECLINED', 'EXPIRED', 'CLOSED_BY_CONFLICT', 'CANCELLED_BY_CLIENT'];
export const STATUS_FILTERS = [
  { status: '', label: '전체' }, { status: 'PENDING', label: '응답 대기' }, { status: 'ACCEPTED', label: '확정' },
  { status: 'DECLINED', label: '거절' }, { status: 'EXPIRED', label: '만료' }, { status: 'CLOSED_BY_CONFLICT', label: '자동 마감' },
  { status: 'CANCELLED_BY_CLIENT', label: '취소' },
] as const;
