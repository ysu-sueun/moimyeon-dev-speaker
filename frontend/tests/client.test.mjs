// 7b 섭외자 화면 계산·검증 (요구서 7장 "불가 시간은 선택 불가", 3b 대체 표의 catalog.test.mjs 자리: 조건 검색·가능 시간).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { parseQuery, queryString, checkQuery, dayTimes, startOptions, endOptions, fitsWindows, addSlot, moveSlot, requestInput, retrySearch, EMPTY_QUERY }
  from '../src/client.ts';

test('search conditions round-trip through the address bar in a fixed order', () => {
  const q = { ...EMPTY_QUERY, date: '2030-01-07', field: 'PRIVACY', sido: 'SEOUL', sigungu: '중구', start: '10:00', end: '12:00' };
  const qs = queryString(q);
  assert.equal(qs, 'field=PRIVACY&sido=SEOUL&sigungu=%EC%A4%91%EA%B5%AC&date=2030-01-07&start=10%3A00&end=12%3A00');
  assert.deepEqual(parseQuery(qs), q);
  assert.equal(queryString({ ...EMPTY_QUERY, date: '2030-01-07' }), 'date=2030-01-07', '빈 값은 뺀다');
  assert.deepEqual(parseQuery('date=2030-01-07&junk=1'), { ...EMPTY_QUERY, date: '2030-01-07' });
});

test('checkQuery mirrors the server rules', () => {
  const q = over => ({ ...EMPTY_QUERY, ...over });
  assert.equal(checkQuery(q({})), null);
  assert.match(checkQuery(q({ sigungu: '중구' })), /시\/도를 먼저/);
  assert.match(checkQuery(q({ date: '2030-01-07', start: '10:00' })), /함께/);
  assert.match(checkQuery(q({ start: '10:00', end: '11:00' })), /날짜를 먼저/);
  assert.match(checkQuery(q({ date: '2030-01-07', start: '11:00', end: '11:00' })), /순서대로/);
  assert.match(checkQuery(q({ date: '2030-02-30' })), /날짜/);
  assert.equal(checkQuery(q({ sido: 'SEOUL', sigungu: '중구', date: '2030-01-07', start: '10:00', end: '12:00' })), null);
});

test('dayTimes lists every 30 minutes', () => {
  const times = dayTimes();
  assert.equal(times.length, 48);
  assert.deepEqual([times[0], times[1], times.at(-1)], ['00:00', '00:30', '23:30']);
});

test('only times inside the open windows can be picked', () => {
  const windows = [{ start: '09:00', end: '12:30' }, { start: '15:30', end: '18:00' }];
  assert.deepEqual(startOptions(windows), ['09:00', '09:30', '10:00', '10:30', '11:00', '11:30', '12:00', '15:30', '16:00', '16:30', '17:00', '17:30']);
  assert.deepEqual(endOptions(windows, '11:00'), ['11:30', '12:00', '12:30'], '창 끝을 넘는 종료 시각은 없음');
  assert.deepEqual(endOptions(windows, '15:30'), ['16:00', '16:30', '17:00', '17:30', '18:00']);
  assert.deepEqual(endOptions(windows, '13:00'), [], '창 밖 시작 시각');
  for (const s of startOptions(windows)) for (const e of endOptions(windows, s)) assert.ok(fitsWindows(windows, s, e), `${s}~${e}`);
  assert.equal(fitsWindows(windows, '12:00', '16:00'), false, '두 창에 걸친 구간');
});

test('odd window edges stay selectable', () => {
  const windows = [{ start: '09:10', end: '10:20' }];
  assert.deepEqual(startOptions(windows), ['09:10', '09:30']);
  assert.deepEqual(endOptions(windows, '09:10'), ['10:00', '10:20']);
  assert.deepEqual(endOptions(windows, '09:30'), ['10:00', '10:20']);
  assert.deepEqual(startOptions([{ start: '09:00', end: '09:20' }]), [], '30분이 안 되는 창');
});

test('addSlot keeps rank order and server limits', () => {
  let slots = addSlot([], '2030-01-07', '10:00', '12:00');
  slots = addSlot(slots, '2030-01-07', '12:00', '13:00');                     // 맞닿음 허용
  assert.throws(() => addSlot(slots, '2030-01-07', '11:30', '12:30'), /1순위 희망 일정과 겹칩니다/);
  slots = addSlot(slots, '2030-01-08', '10:00', '11:00');
  assert.throws(() => addSlot(slots, '2030-01-09', '10:00', '11:00'), /3개까지/);
  assert.throws(() => addSlot([], '2030-01-07', '12:00', '12:00'), /늦어야/);
  assert.throws(() => addSlot([], '', '10:00', '11:00'), /날짜와/);
  assert.deepEqual(slots.map(s => s.startsAt), ['2030-01-07T10:00', '2030-01-07T12:00', '2030-01-08T10:00']);
  assert.deepEqual(moveSlot(slots, 2, -1).map(s => s.startsAt), ['2030-01-07T10:00', '2030-01-08T10:00', '2030-01-07T12:00']);
  assert.equal(moveSlot(slots, 0, -1), slots, '맨 위는 그대로');
});

const form = (over = {}) => ({ orgName: ' 가나다 ', contactName: '박담당', contactPhone: '010-3333-4444', topic: '개인정보', requestNote: ' ',
  audience: '전 직원', expectedHeadcount: '40', sido: 'SEOUL', sigungu: '중구', addressDetail: '세종대로 1', budget: '', ...over });
const slot = [{ startsAt: '2030-01-07T10:00', endsAt: '2030-01-07T12:00' }];

test('requestInput builds the server body', () => {
  assert.deepEqual(requestInput(5, form(), slot), { instructorId: 5, orgName: '가나다', contactName: '박담당', contactPhone: '010-3333-4444',
    topic: '개인정보', requestNote: null, audience: '전 직원', expectedHeadcount: 40, sido: 'SEOUL', sigungu: '중구', addressDetail: '세종대로 1',
    budget: null, slots: slot });
  assert.equal(requestInput(5, form({ budget: '300000' }), slot).budget, 300000);
});

test('requestInput rejects what the server would reject', () => {
  const bad = [[{ orgName: '' }, /기관/], [{ orgName: 'x'.repeat(101) }, /100자/], [{ contactPhone: 'abc' }, /연락처 형식/],
    [{ topic: '' }, /강의 주제/], [{ requestNote: 'x'.repeat(2001) }, /2000자/], [{ audience: '' }, /교육 대상/],
    [{ expectedHeadcount: '0' }, /예상 인원/], [{ expectedHeadcount: '1.5' }, /예상 인원/], [{ expectedHeadcount: '' }, /예상 인원/],
    [{ sido: '' }, /시\/도/], [{ sigungu: ' ' }, /시\/군\/구/], [{ addressDetail: '' }, /상세 주소/], [{ budget: '-1' }, /예산/]];
  for (const [over, message] of bad) assert.throws(() => requestInput(5, form(over), slot), message, JSON.stringify(over));
  assert.throws(() => requestInput(5, form(), []), /희망 일정/);
});

test('retrySearch keeps the date, time and venue region', () => {
  assert.equal(retrySearch({ sido: 'SEOUL', sigungu: '중구' }, { startsAt: '2030-01-07T10:30:00', endsAt: '2030-01-07T12:00:00' }),
    '#/?sido=SEOUL&sigungu=%EC%A4%91%EA%B5%AC&date=2030-01-07&start=10%3A30&end=12%3A00');
});
