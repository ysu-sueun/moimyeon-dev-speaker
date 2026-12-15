// 시각 입력 칸. 옛 모집 일정 편집기(ScheduleEditor)에서 남긴 부분으로, 강사 요일별 가능 시간 입력(Host.tsx)에서 쓴다.
import type { TimeRange } from './schedule.ts';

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
