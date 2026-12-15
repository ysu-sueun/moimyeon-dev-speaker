export type TimeRange = { start: string; end: string };
export type Session = { startsAt: string; endsAt: string };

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
