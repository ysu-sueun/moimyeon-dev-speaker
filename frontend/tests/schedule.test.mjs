// schedule.ts 에서 남은 날짜·시각 함수(instructor.ts·client.ts 가 씀)의 동작을 고정하는 테스트다.
// 8b: 옛 모집 일정 생성(generateSchedule)·검사(validateSchedule)를 지우며 그 테스트 6건도 지웠다.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { calendarDate, weekday, sessionOn } from '../src/schedule.ts';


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
