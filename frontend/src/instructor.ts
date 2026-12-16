// 7a 강사 화면의 계산·검증 (React 없이 테스트할 수 있게 분리). 서버가 최종 판단하고, 여기서는 보내기 전에 흔한 실수만 막는다.
import { calendarDate, sessionOn, weekday } from './schedule.ts';

/** 서버 요일 번호(ISO: 월=1 … 일=7). schedule.ts 의 weekday()는 월=0 이므로 +1 해서 맞춘다. */
export const WEEKDAYS = [1, 2, 3, 4, 5, 6, 7] as const;
export const WEEKDAY_LABEL: Record<number, string> = { 1: '월', 2: '화', 3: '수', 4: '목', 5: '금', 6: '토', 7: '일' };
export const MAX_RULES_PER_WEEKDAY = 10;

export type Item = { code: string; label: string };
export type RuleRow = { weekday: number; start: string; end: string };
export type Window = { start: string; end: string };
export type Block = { id: number; kind: 'EXTERNAL_LECTURE' | 'PERSONAL'; startsAt: string; endsAt: string; memo: string | null };
export type Booking = { id: number; startsAt: string; endsAt: string; status: string };
export type OwnDay = { date: string; bookable: boolean; rules: Window[]; open: Window[] };
export type OwnCalendar = { from: string; to: string; firstBookableDate: string; lastVisibleDate: string;
  rules: RuleRow[]; blocks: Block[]; bookings: Booking[]; days: OwnDay[] };

export const BLOCK_KIND: Record<Block['kind'], string> = { EXTERNAL_LECTURE: '외부 강의', PERSONAL: '개인 일정' };
export const FEE_TYPE: Record<string, string> = { HOURLY: '시간당', PER_LECTURE: '건당', NEGOTIABLE: '협의' };
export const DECLINE_REASONS: Item[] = [
  { code: 'SCHEDULE', label: '일정 불가' }, { code: 'TOPIC_MISMATCH', label: '주제 불일치' },
  { code: 'TERMS_MISMATCH', label: '조건 불일치' }, { code: 'OTHER', label: '기타' },
];

/** "2030-01-07T10:00:00" → 분 단위 비교용 "2030-01-07T10:00". 서버 시각은 모두 한국 시각이다. */
export const minute = (value: string) => value.slice(0, 16);

// ---------- 요일별 가능 시간 ----------

/** 보내기 전 검사. 서버(결정 012)와 같은 기준: 시각 형식, 시작 < 종료, 같은 요일에서 겹치면 안 됨(맞닿으면 서버가 합침). */
export function checkRules(rows: RuleRow[]): string | null {
  for (const row of rows) {
    try { sessionOn('2030-01-07', row); }
    catch { return `${WEEKDAY_LABEL[row.weekday] ?? '?'}요일: 시작·종료 시각을 00:00~23:59 사이에서 순서대로 입력하세요.`; }
  }
  for (const day of WEEKDAYS) {
    const sorted = rows.filter(r => r.weekday === day).sort((a, b) => a.start.localeCompare(b.start));
    for (let i = 1; i < sorted.length; i++)
      if (sorted[i].start < sorted[i - 1].end)
        return `${WEEKDAY_LABEL[day]}요일에 겹치는 시간이 있습니다: ${sorted[i - 1].start}~${sorted[i - 1].end}, ${sorted[i].start}~${sorted[i].end}`;
    if (sorted.length > MAX_RULES_PER_WEEKDAY) return `한 요일에 가능 시간은 ${MAX_RULES_PER_WEEKDAY}개까지 등록할 수 있습니다.`;
  }
  return null;
}

/** 요일 순, 시작 순으로 정렬한 규칙. */
export function sortRules(rows: RuleRow[]) {
  return [...rows].sort((a, b) => a.weekday - b.weekday || a.start.localeCompare(b.start));
}

// ---------- 달력 ----------

/** "2030-01" 달의 칸: 월요일 시작, 앞쪽 빈칸은 null. from·to 는 서버 조회 범위. */
export function monthCells(month: string) {
  const first = calendarDate(month + '-01');
  const last = new Date(first);
  last.setUTCMonth(last.getUTCMonth() + 1, 0);
  const cells: (string | null)[] = Array.from({ length: weekday(first) }, () => null);
  for (let d = 1; d <= last.getUTCDate(); d++) cells.push(month + '-' + String(d).padStart(2, '0'));
  return { from: cells.find(Boolean) as string, to: last.toISOString().slice(0, 10), cells };
}

export function shiftMonth(month: string, by: number) {
  const date = calendarDate(month + '-01');
  date.setUTCMonth(date.getUTCMonth() + by);
  return date.toISOString().slice(0, 7);
}

/** date 하루에 걸친 일정(여러 날에 걸친 외부 일정 포함). */
export function onDate<T extends { startsAt: string; endsAt: string }>(date: string, items: T[]) {
  const lo = date + 'T00:00', hi = nextDate(date) + 'T00:00';
  return items.filter(i => minute(i.startsAt) < hi && minute(i.endsAt) > lo).sort((a, b) => a.startsAt.localeCompare(b.startsAt));
}

function nextDate(date: string) {
  const d = calendarDate(date);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().slice(0, 10);
}

export type DayTone = 'booked' | 'open' | 'closed' | 'off';

/** 강사 본인 달력 한 칸의 요약. */
export function dayStatus(day: OwnDay, bookings: Booking[]): { tone: DayTone; label: string } {
  const lectures = onDate(day.date, bookings.filter(b => b.status !== 'CANCELLED'));
  if (lectures.length) return { tone: 'booked', label: `확정 ${lectures.length}건` };
  if (!day.rules.length) return { tone: 'off', label: '쉬는 날' };
  if (!day.open.length) return { tone: 'closed', label: '모두 막힘' };
  return day.bookable ? { tone: 'open', label: '요청 가능' } : { tone: 'closed', label: '기간 밖' };
}

/** 외부 일정을 넣으려는 구간과 실제로 겹치는 확정 강의(서버도 이 경우 409). 맞닿으면 겹치지 않는다. */
export function hitsBookings(startsAt: string, endsAt: string, bookings: Booking[]) {
  const s = minute(startsAt), e = minute(endsAt);
  return bookings.filter(b => b.status !== 'CANCELLED' && minute(b.startsAt) < e && s < minute(b.endsAt));
}

// ---------- 강사 프로필 ----------

export type RegionRow = { sido: string; sigungu: string };
/** specialties: 분야 코드 → 쉼표로 나눈 세부 분야 입력값 (결정 021 H). */
export type ProfileForm = {
  intro: string; fields: string[]; mainTopics: string; careerSummary: string; baseSido: string; baseSigungu: string;
  regions: RegionRow[]; feeType: string; feeAmount: string; contactPhone: string; contactEmail: string;
  jobTitle: string; lectureHistory: string; specialties: Record<string, string>;
};
export const MAX_SPECIALTIES = 8;
export type Specialty = { field: string; tag: string };

/** "피드백, 1:1 면담" 같은 입력을 고른 분야의 세부 분야 목록으로. 고르지 않은 분야의 입력은 버린다. */
export function specialtyInput(fields: string[], specialties: Record<string, string>): Specialty[] {
  const out: Specialty[] = [];
  for (const field of new Set(fields)) for (const raw of (specialties[field] ?? '').split(',')) {
    const tag = raw.trim();
    if (!tag) continue;
    if (tag.length > 20) throw new Error(`세부 분야는 하나에 20자까지 입력할 수 있습니다: ${tag}`);
    if (!out.some(s => s.field === field && s.tag === tag)) out.push({ field, tag });
  }
  if (out.length > MAX_SPECIALTIES) throw new Error(`세부 분야는 모두 ${MAX_SPECIALTIES}개까지 입력할 수 있습니다.`);
  return out;
}

const text = (value: string, max: number, label: string) => {
  const v = value.trim();
  if (!v) throw new Error(`${label}을(를) 입력하세요.`);
  if (v.length > max) throw new Error(`${label}은(는) ${max}자까지 입력할 수 있습니다.`);
  return v;
};

/** 화면 입력 → PUT /api/me/instructor-profile 본문. 서버(InstructorProfiles.validate)와 같은 기준으로 먼저 막는다. */
export function profileInput(f: ProfileForm, maxRegions = 30) {
  const intro = text(f.intro, 1000, '소개');
  const jobTitle = text(f.jobTitle, 30, '직업·활동');
  if (!f.fields.length) throw new Error('강의 분야를 하나 이상 고르세요.');
  const specialties = specialtyInput(f.fields, f.specialties);
  const mainTopics = text(f.mainTopics, 300, '대표 강의');
  const lectureHistory = f.lectureHistory.trim() || null;
  if (lectureHistory && lectureHistory.length > 500) throw new Error('출강 사례는 500자까지 입력할 수 있습니다.');
  const careerSummary = text(f.careerSummary, 1000, '경력 요약');
  if (!f.baseSido) throw new Error('활동 지역 시/도를 고르세요.');
  const regions = f.regions.filter(r => r.sido).map(r => ({ sido: r.sido, sigungu: r.sigungu.trim() || null }));
  if (!regions.length) throw new Error('출강 가능 지역을 하나 이상 고르세요.');
  if (regions.some(r => r.sigungu && r.sigungu.length > 30) || f.baseSigungu.trim().length > 30) throw new Error('시/군/구는 30자까지 입력할 수 있습니다.');
  if (regions.length > maxRegions) throw new Error(`출강 가능 지역은 ${maxRegions}개까지 등록할 수 있습니다.`);
  if (!FEE_TYPE[f.feeType]) throw new Error('강의료 기준을 고르세요.');
  let feeAmount: number | null = null;
  if (f.feeType !== 'NEGOTIABLE') {
    feeAmount = Number(f.feeAmount);
    if (f.feeAmount.trim() === '' || !Number.isInteger(feeAmount) || feeAmount < 0) throw new Error('강의료 금액을 0원 이상 정수로 입력하세요.');
  }
  const contactPhone = text(f.contactPhone, 20, '연락처 전화번호');
  if (!/^[+0-9() -]{7,20}$/.test(contactPhone)) throw new Error('연락처 전화번호 형식을 확인하세요.');
  const contactEmail = text(f.contactEmail, 255, '연락처 이메일');
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(contactEmail)) throw new Error('연락처 이메일 형식을 확인하세요.');
  return { intro, fields: [...new Set(f.fields)], mainTopics, careerSummary, baseSido: f.baseSido, baseSigungu: f.baseSigungu.trim() || null,
    regions, feeType: f.feeType, feeAmount, contactPhone, contactEmail, jobTitle, lectureHistory, specialties };
}

export function feeText(feeType: string, feeAmount: number | null) {
  if (feeType === 'NEGOTIABLE' || feeAmount == null) return '협의';
  return `${FEE_TYPE[feeType]} ${feeAmount.toLocaleString('ko-KR')}원`;
}

// ---------- 표시 ----------

/** "2030-01-07T10:00:00" → "1월 7일(월) 10:00" */
export function when(value: string) {
  const date = calendarDate(value.slice(0, 10));
  return `${date.getUTCMonth() + 1}월 ${date.getUTCDate()}일(${WEEKDAY_LABEL[weekday(date) + 1]}) ${value.slice(11, 16)}`;
}

/** "2030-01-07" → "1월 7일(월)" */
export function dateLabel(date: string) {
  return when(date + 'T00:00').slice(0, -6);
}

/** 같은 날이면 "1월 7일(월) 10:00~12:00", 아니면 양쪽 날짜를 모두 쓴다. */
export function span(startsAt: string, endsAt: string) {
  return startsAt.slice(0, 10) === endsAt.slice(0, 10) ? `${when(startsAt)}~${endsAt.slice(11, 16)}` : `${when(startsAt)} ~ ${when(endsAt)}`;
}
