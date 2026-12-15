import { useState } from 'react';
import {
  calendarDate, generateSchedule, sessionOn, validateSchedule, weekday, weekdays,
} from './schedule.ts';
import type { ScheduleRule, Session, TimeRange } from './schedule.ts';

export type ScheduleDraft = {
  rule: ScheduleRule;
  preview: Session[] | null;
  accepted: boolean;
  dirty: boolean;
  edited: boolean;
};

export function newSchedule(): ScheduleDraft {
  return {
    rule: {
      anchor: '', direction: 'first', count: '8', days: [], common: { start: '', end: '' },
      separate: false, byDay: {},
    },
    preview: null, accepted: false, dirty: false, edited: false,
  };
}

export function TimeField({ label, value, clock12, onChange }: {
  label: string; value: string; clock12: boolean; onChange: (value: string) => void;
}) {
  const validTime = /^(?:[01]\d|2[0-3]):[0-5]\d$/.test(value);
  const hour = validTime ? Number(value.slice(0, 2)) : 0;
  const afternoon = hour >= 12;
  return clock12 ? <div className="time-field">
    <span>{label}</span>
    <select aria-label={label + ' 오전·오후'} value={afternoon ? 'PM' : 'AM'}
      onChange={e => onChange(String(hour % 12 + (e.target.value === 'PM' ? 12 : 0)).padStart(2, '0') + ':' + (validTime ? value.slice(3) : '00'))}>
      <option value="AM">오전</option><option value="PM">오후</option>
    </select>
    <select aria-label={label + ' 시'} value={validTime ? hour % 12 || 12 : ''}
      onChange={e => onChange(String(Number(e.target.value) % 12 + (afternoon ? 12 : 0)).padStart(2, '0') + ':' + (validTime ? value.slice(3) : '00'))}>
      <option value="" disabled>시</option>
      {Array.from({ length: 12 }, (_, i) => <option key={i} value={i + 1}>{i + 1}시</option>)}
    </select>
    <input aria-label={label + ' 분'} inputMode="numeric" type="number" min={0} max={59}
      value={validTime ? Number(value.slice(3)) : ''}
      onChange={e => {
        const minute = e.target.valueAsNumber;
        if (Number.isInteger(minute) && minute >= 0 && minute <= 59) {
          onChange(String(hour).padStart(2, '0') + ':' + String(minute).padStart(2, '0'));
        }
      }} />
  </div> : <label>{label}
    <input type="text" placeholder="19:30" maxLength={5} value={value} onChange={e => onChange(e.target.value)} />
  </label>;
}

export function TimeFields({ range, clock12, onChange }: {
  range: TimeRange; clock12: boolean; onChange: (value: TimeRange) => void;
}) {
  return <div className="schedule-times">
    <TimeField label="시작 시간" value={range.start} clock12={clock12} onChange={start => onChange({ ...range, start })} />
    <TimeField label="종료 시간" value={range.end} clock12={clock12} onChange={end => onChange({ ...range, end })} />
  </div>;
}

function CalendarPreview({ sessions }: { sessions: Session[] }) {
  const dates = new Set(sessions.map(session => session.startsAt.slice(0, 10)));
  const months = [...new Set([...dates].map(date => date.slice(0, 7)))];
  return <div className="schedule-calendars">{months.map(month => {
    const first = calendarDate(month + '-01');
    const last = new Date(first);
    last.setUTCMonth(last.getUTCMonth() + 1, 0);
    return <section key={month} aria-label={month}>
      <strong>{month}</strong>
      <div className="schedule-calendar">
        {weekdays.map(day => <span key={day}>{day}</span>)}
        {Array.from({ length: weekday(first) }, (_, i) => <span key={'gap' + i} />)}
        {Array.from({ length: last.getUTCDate() }, (_, i) => {
          const day = i + 1;
          const scheduled = dates.has(month + '-' + String(day).padStart(2, '0'));
          return <span key={day} className={scheduled ? 'scheduled' : undefined}
            aria-label={scheduled ? day + '일 수업' : undefined}>{day}</span>;
        })}
      </div>
    </section>;
  })}</div>;
}

export function ScheduleEditor({ draft, oneDay, onChange }: {
  draft: ScheduleDraft; oneDay: boolean; onChange: (value: ScheduleDraft) => void;
}) {
  const [clock12, setClock12] = useState(false);
  const [error, setError] = useState('');
  const [editIndex, setEditIndex] = useState<number>();
  const [editDate, setEditDate] = useState('');
  const [editTime, setEditTime] = useState<TimeRange>({ start: '', end: '' });
  const { rule, preview } = draft;

  function updateRule(fields: Partial<ScheduleRule>) {
    setError('');
    setEditIndex(undefined);
    onChange({ ...draft, rule: { ...rule, ...fields }, dirty: true, accepted: false });
  }

  function generate() {
    try {
      const sessions = generateSchedule(rule, oneDay);
      if (draft.edited && !window.confirm('다시 생성하면 개별 수정한 회차가 초기화됩니다. 계속할까요?')) return;
      setEditIndex(undefined);
      setError('');
      onChange({ ...draft, preview: sessions, dirty: false, edited: false, accepted: false });
    } catch (problem) {
      setError((problem as Error).message);
    }
  }

  function saveEdit(index: number) {
    if (!preview) return;
    try {
      const replacement = sessionOn(editDate, editTime);
      const sessions = validateSchedule(preview.map((session, i) => i === index ? replacement : session));
      setEditIndex(undefined);
      setError('');
      onChange({ ...draft, preview: sessions, edited: true, accepted: false });
    } catch (problem) {
      setError((problem as Error).message);
    }
  }

  const firstDate = preview?.[0].startsAt.slice(0, 10);
  const lastDate = preview?.at(-1)?.startsAt.slice(0, 10);
  const durationDays = firstDate && lastDate
    ? Math.round((calendarDate(lastDate).getTime() - calendarDate(firstDate).getTime()) / 86_400_000) + 1 : 0;

  function displayTime(value: string) {
    const time = value.slice(11);
    const hour = Number(time.slice(0, 2));
    return clock12 ? (hour >= 12 ? '오후 ' : '오전 ') + (hour % 12 || 12) + time.slice(2) : time;
  }

  return <div className="schedule-editor">
    {!oneDay && <label>기준일 종류<select value={rule.direction}
      onChange={e => updateRule({ direction: e.target.value === 'last' ? 'last' : 'first' })}>
      <option value="first">첫 수업일</option><option value="last">마지막 수업일</option>
    </select></label>}
    <label>{oneDay ? '수업 날짜' : rule.direction === 'first' ? '첫 수업일' : '마지막 수업일'}
      <input type="date" value={rule.anchor} onChange={e => updateRule({ anchor: e.target.value })} />
    </label>
    {!oneDay && <>
      <label>총 회차<input type="number" min={2} max={100} value={rule.count}
        onChange={e => updateRule({ count: e.target.value })} /></label>
      <div role="group" aria-label="매주 수업 요일" className="schedule-weekdays">
        {weekdays.map((day, i) => <button key={day} type="button" className="secondary"
          aria-pressed={rule.days.includes(i)} onClick={() => {
            const days = rule.days.includes(i) ? rule.days.filter(value => value !== i) : [...rule.days, i];
            const byDay = { ...rule.byDay };
            if (rule.separate && days.includes(i)) byDay[i] ??= rule.common;
            updateRule({ days, byDay });
          }}>{day}</button>)}
      </div>
      <p>주 {rule.days.length}회 · 한국 시각</p>
      <label>요일별 시간 설정<select value={rule.separate ? 'separate' : 'common'}
        onChange={e => {
          const separate = e.target.value === 'separate';
          const byDay = { ...rule.byDay };
          if (separate) for (const day of rule.days) byDay[day] ??= rule.common;
          updateRule({ separate, byDay });
        }}>
        <option value="common">공통 시간</option><option value="separate">요일마다 지정</option>
      </select></label>
    </>}
    <label>시간 표시<select value={clock12 ? '12' : '24'} onChange={e => setClock12(e.target.value === '12')}>
      <option value="24">24시간제</option><option value="12">12시간제</option>
    </select></label>
    <div className={'schedule-expand' + (!oneDay && rule.separate ? ' expanded' : '')}>
      <div inert={oneDay || !rule.separate}>{!oneDay && weekdays.map((day, i) => rule.days.includes(i) &&
        <fieldset key={day}><legend>{day}요일</legend>
          <TimeFields range={rule.byDay[i] ?? rule.common} clock12={clock12}
            onChange={range => updateRule({ byDay: { ...rule.byDay, [i]: range } })} />
        </fieldset>)}</div>
    </div>
    {(oneDay || !rule.separate) && <TimeFields range={rule.common} clock12={clock12}
      onChange={common => updateRule({ common })} />}
    <button type="button" className="secondary" onClick={generate}>일정 미리보기{draft.dirty && preview ? ' 갱신' : ''}</button>
    {preview && !draft.dirty && <div className="editor-schedule-preview">
      <p><strong>총 {preview.length}회</strong> · {firstDate} ~ {lastDate}{!oneDay && ' · 기간 약 ' + Math.ceil(durationDays / 7) + '주'}</p>
      <CalendarPreview sessions={preview} />
      <ol>{preview.map((session, i) => <li key={i}>
        {session.startsAt.slice(0, 10)} ({weekdays[weekday(calendarDate(session.startsAt.slice(0, 10)))]}){' '}
        {displayTime(session.startsAt)} ~ {displayTime(session.endsAt)}
        {!oneDay && (editIndex === i ? <div>
          <label>변경 날짜<input type="date" value={editDate} onChange={e => setEditDate(e.target.value)} /></label>
          <TimeFields range={editTime} clock12={clock12} onChange={setEditTime} />
          <button type="button" onClick={() => saveEdit(i)}>회차 변경 적용</button>{' '}
          <button type="button" className="secondary" onClick={() => { setEditIndex(undefined); setError(''); }}>취소</button>
        </div> : <button type="button" className="secondary" onClick={() => {
          setEditIndex(i);
          setEditDate(session.startsAt.slice(0, 10));
          setEditTime({ start: session.startsAt.slice(11), end: session.endsAt.slice(11) });
          setError('');
          if (draft.accepted) onChange({ ...draft, accepted: false });
        }}>이 회차 수정</button>)}
      </li>)}</ol>
      <button type="button" disabled={draft.accepted || editIndex !== undefined}
        onClick={() => onChange({ ...draft, accepted: true })}>{draft.accepted ? '일정 확인 완료' : '후보 일정 확정'}</button>
    </div>}
    {error && <p role="alert">{error}</p>}
  </div>;
}
