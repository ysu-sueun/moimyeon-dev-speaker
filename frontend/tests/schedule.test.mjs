// schedule.ts 는 강사 가능 시간 입력(4·7a단계)에 다시 쓴다. 지금 동작을 고정해 두는 테스트다.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { calendarDate, weekday, sessionOn, generateSchedule, validateSchedule } from '../src/schedule.ts';

const rule = (over = {}) => ({ anchor: '2030-01-01', direction: 'first', count: '4', days: [1, 3],
  common: { start: '10:00', end: '12:00' }, separate: false, byDay: {}, ...over });

test('weekday counts Monday as 0', () => {
  assert.equal(weekday(calendarDate('2030-01-07')), 0);
  assert.equal(weekday(calendarDate('2030-01-01')), 1);
  assert.equal(weekday(calendarDate('2030-01-06')), 6);
});

test('calendarDate rejects impossible dates', () => {
  assert.throws(() => calendarDate('2030-02-30'));
  assert.throws(() => calendarDate('2030-1-5'));
});

test('sessionOn requires start before end on the same day', () => {
  assert.deepEqual(sessionOn('2030-01-01', { start: '09:00', end: '18:00' }), { startsAt: '2030-01-01T09:00', endsAt: '2030-01-01T18:00' });
  assert.throws(() => sessionOn('2030-01-01', { start: '18:00', end: '18:00' }));
  assert.throws(() => sessionOn('2030-01-01', { start: '22:00', end: '02:00' }), '자정을 넘는 구간은 허용하지 않음');
  assert.throws(() => sessionOn('2030-01-01', { start: '24:00', end: '24:30' }));
});

test('weekly rule walks forward from the first day', () => {
  assert.deepEqual(generateSchedule(rule(), false).map(s => s.startsAt.slice(0, 10)),
    ['2030-01-01', '2030-01-03', '2030-01-08', '2030-01-10']);
});

test('weekly rule from the last day comes back in date order', () => {
  assert.deepEqual(generateSchedule(rule({ anchor: '2030-01-10', direction: 'last', count: '3' }), false).map(s => s.startsAt.slice(0, 10)),
    ['2030-01-03', '2030-01-08', '2030-01-10']);
});

test('per-weekday times override the common time', () => {
  const sessions = generateSchedule(rule({ count: '2', separate: true, byDay: { 3: { start: '14:00', end: '16:00' } } }), false);
  assert.deepEqual(sessions, [{ startsAt: '2030-01-01T10:00', endsAt: '2030-01-01T12:00' }, { startsAt: '2030-01-03T14:00', endsAt: '2030-01-03T16:00' }]);
});

test('one-day rule returns exactly one session', () => {
  assert.deepEqual(generateSchedule(rule(), true), [{ startsAt: '2030-01-01T10:00', endsAt: '2030-01-01T12:00' }]);
});

test('anchor weekday must be one of the selected days', () => {
  assert.throws(() => generateSchedule(rule({ days: [3] }), false));
});

test('validateSchedule allows touching sessions but rejects overlaps (decision 004)', () => {
  const a = { startsAt: '2030-01-01T10:00', endsAt: '2030-01-01T12:00' };
  assert.equal(validateSchedule([{ startsAt: '2030-01-01T12:00', endsAt: '2030-01-01T13:00' }, a]).length, 2);
  assert.throws(() => validateSchedule([a, { startsAt: '2030-01-01T11:59', endsAt: '2030-01-01T13:00' }]));
});
