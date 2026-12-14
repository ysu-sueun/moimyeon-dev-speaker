export type TimeRange = { start: string; end: string };
export type Session = { startsAt: string; endsAt: string };
export type ScheduleRule = {
  anchor: string;
  direction: 'first' | 'last';
  count: string;
  days: number[];
  common: TimeRange;
  separate: boolean;
  byDay: Partial<Record<number, TimeRange>>;
};

export const weekdays = ['월', '화', '수', '목', '금', '토', '일'];

export function calendarDate(value: string) {
  const date = new Date(value + 'T00:00:00Z');
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || !Number.isFinite(date.getTime())
    || date.toISOString().slice(0, 10) !== value) throw new Error('날짜를 입력해 주세요.');
  return date;
}

export function weekday(date: Date) {
  return (date.getUTCDay() + 6) % 7;
}

export function sessionOn(day: string, range: TimeRange): Session {
  calendarDate(day);
  if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(range.start)
    || !/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(range.end)
    || range.start >= range.end) throw new Error('같은 날의 시작·종료 시간을 순서대로 입력해 주세요.');
  return { startsAt: day + 'T' + range.start, endsAt: day + 'T' + range.end };
}

export function generateSchedule(rule: ScheduleRule, oneDay: boolean) {
  const cursor = calendarDate(rule.anchor);
  if (oneDay) return [sessionOn(rule.anchor, rule.common)];
  const count = Number(rule.count);
  if (!Number.isInteger(count) || count < 2 || count > 100) throw new Error('총 회차를 2~100회로 입력해 주세요.');
  if (!rule.days.includes(weekday(cursor))) throw new Error('기준일의 요일을 수업 요일에 포함해 주세요.');
  const sessions: Session[] = [];
  while (sessions.length < count) {
    const day = weekday(cursor);
    if (rule.days.includes(day)) {
      sessions.push(sessionOn(cursor.toISOString().slice(0, 10), rule.separate
        ? rule.byDay[day] ?? rule.common : rule.common));
    }
    cursor.setUTCDate(cursor.getUTCDate() + (rule.direction === 'first' ? 1 : -1));
  }
  return rule.direction === 'first' ? sessions : sessions.reverse();
}

export function validateSchedule(sessions: Session[]) {
  const ordered = [...sessions].sort((a, b) => a.startsAt.localeCompare(b.startsAt));
  ordered.forEach((session, index) => {
    sessionOn(session.startsAt.slice(0, 10), {
      start: session.startsAt.slice(11), end: session.endsAt.slice(11),
    });
    if (index > 0 && ordered[index - 1].endsAt > session.startsAt) {
      throw new Error('한 후보 안에서 수업 회차가 겹칩니다.');
    }
  });
  return ordered;
}
