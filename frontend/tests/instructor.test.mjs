// 7a 강사 화면 계산·검증 (요구서 7장 "가능 일정 계산과 시간 겹침 표시", 3b 대체 표의 registration.test.mjs 자리).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { checkRules, monthCells, shiftMonth, onDate, dayStatus, hitsBookings, profileInput, when, span, dateLabel, sortRules }
  from '../src/instructor.ts';

const rule = (weekday, start, end) => ({ weekday, start, end });

test('checkRules accepts touching ranges and rejects overlaps on the same weekday only', () => {
  assert.equal(checkRules([rule(1, '09:00', '12:00'), rule(1, '12:00', '15:00'), rule(2, '10:00', '11:00')]), null, '맞닿으면 허용(서버가 합침)');
  assert.equal(checkRules([rule(1, '09:00', '12:00'), rule(2, '11:00', '13:00')]), null, '다른 요일은 겹쳐도 됨');
  assert.match(checkRules([rule(1, '13:00', '15:00'), rule(1, '09:00', '13:30')]), /월요일에 겹치는 시간.*09:00~13:30, 13:00~15:00/);
});

test('checkRules rejects bad times and too many ranges', () => {
  assert.match(checkRules([rule(3, '18:00', '09:00')]), /^수요일: 시작·종료/);
  assert.match(checkRules([rule(3, '9:00', '10:00')]), /^수요일/);
  assert.match(checkRules([rule(7, '24:00', '24:30')]), /^일요일/);
  const many = Array.from({ length: 11 }, (_, i) => rule(5, `${String(i + 8).padStart(2, '0')}:00`, `${String(i + 8).padStart(2, '0')}:30`));
  assert.match(checkRules(many), /10개까지/);
  assert.equal(checkRules(many.slice(0, 10)), null);
});

test('sortRules orders by weekday then start', () => {
  assert.deepEqual(sortRules([rule(2, '09:00', '10:00'), rule(1, '13:00', '14:00'), rule(1, '08:00', '09:00')]).map(r => `${r.weekday} ${r.start}`),
    ['1 08:00', '1 13:00', '2 09:00']);
});

test('monthCells starts on Monday and covers the whole month', () => {
  const jan = monthCells('2030-01');                 // 2030-01-01 은 화요일
  assert.equal(jan.cells[0], null);
  assert.equal(jan.cells[1], '2030-01-01');
  assert.equal(jan.cells.length, 1 + 31);
  assert.deepEqual([jan.from, jan.to], ['2030-01-01', '2030-01-31']);
  const feb = monthCells('2032-02');                 // 윤년, 2032-02-01 은 일요일
  assert.equal(feb.cells.filter(Boolean).length, 29);
  assert.equal(feb.cells.indexOf('2032-02-01'), 6);
  assert.deepEqual([shiftMonth('2030-01', -1), shiftMonth('2030-12', 1)], ['2029-12', '2031-01']);
});

const booking = (id, s, e, status = 'CONFIRMED') => ({ id, startsAt: s + ':00', endsAt: e + ':00', status });

test('onDate keeps items touching the day including multi-day blocks', () => {
  const items = [booking(1, '2030-01-07T10:00', '2030-01-07T12:00'), booking(2, '2030-01-06T22:00', '2030-01-08T01:00'),
    booking(3, '2030-01-06T20:00', '2030-01-07T00:00'), booking(4, '2030-01-08T00:00', '2030-01-08T02:00')];
  assert.deepEqual(onDate('2030-01-07', items).map(i => i.id), [2, 1], '자정에 끝나거나 다음날 0시에 시작하면 제외');
});

test('dayStatus summarizes the instructor calendar cell', () => {
  const day = (over = {}) => ({ date: '2030-01-07', bookable: true, rules: [{ start: '09:00', end: '18:00' }], open: [{ start: '09:00', end: '18:00' }], ...over });
  assert.deepEqual(dayStatus(day(), []), { tone: 'open', label: '요청 가능' });
  assert.deepEqual(dayStatus(day({ bookable: false }), []), { tone: 'closed', label: '기간 밖' });
  assert.deepEqual(dayStatus(day({ open: [] }), []), { tone: 'closed', label: '모두 막힘' });
  assert.deepEqual(dayStatus(day({ rules: [], open: [] }), []), { tone: 'off', label: '쉬는 날' });
  const lecture = booking(1, '2030-01-07T10:00', '2030-01-07T12:00');
  assert.deepEqual(dayStatus(day(), [lecture, booking(2, '2030-01-08T10:00', '2030-01-08T12:00')]), { tone: 'booked', label: '확정 1건' });
  assert.deepEqual(dayStatus(day(), [{ ...lecture, status: 'COMPLETED' }]).label, '확정 1건', '완료된 강의도 그날 일정');
  assert.deepEqual(dayStatus(day(), [{ ...lecture, status: 'CANCELLED' }]).tone, 'open');
});

test('hitsBookings shows only real overlaps with lectures (touching is fine)', () => {
  const lectures = [booking(1, '2030-01-07T10:00', '2030-01-07T12:00'), booking(2, '2030-01-07T14:00', '2030-01-07T15:00', 'CANCELLED')];
  assert.deepEqual(hitsBookings('2030-01-07T11:30', '2030-01-07T13:00', lectures).map(b => b.id), [1]);
  assert.deepEqual(hitsBookings('2030-01-07T12:00', '2030-01-07T13:00', lectures), [], '끝나는 시각에 시작');
  assert.deepEqual(hitsBookings('2030-01-07T08:00', '2030-01-07T10:00', lectures), [], '시작 시각에 끝남');
  assert.deepEqual(hitsBookings('2030-01-07T14:00', '2030-01-07T15:00', lectures), [], '취소된 강의는 무시');
});

const form = (over = {}) => ({ intro: ' 소개 ', fields: ['PRIVACY', 'PRIVACY'], mainTopics: '개인정보', careerSummary: '3년', baseSido: 'SEOUL',
  baseSigungu: ' ', regions: [{ sido: 'SEOUL', sigungu: '' }, { sido: 'GYEONGGI', sigungu: ' 성남시 ' }, { sido: '', sigungu: '' }],
  feeType: 'HOURLY', feeAmount: '150000', contactPhone: '010-1234-5678', contactEmail: 't@example.test',
  jobTitle: ' 기업교육 강사 ', lectureHistory: ' ', specialties: { PRIVACY: '개인정보, 보안 ,개인정보', LEADERSHIP: '버림' }, ...over });

test('profileInput builds the server body', () => {
  assert.deepEqual(profileInput(form()), { intro: '소개', fields: ['PRIVACY'], mainTopics: '개인정보', careerSummary: '3년', baseSido: 'SEOUL',
    baseSigungu: null, regions: [{ sido: 'SEOUL', sigungu: null }, { sido: 'GYEONGGI', sigungu: '성남시' }],
    feeType: 'HOURLY', feeAmount: 150000, contactPhone: '010-1234-5678', contactEmail: 't@example.test',
    // 결정 021 G·H: 직업·활동(필수), 출강 사례(선택), 고른 분야의 세부 분야(중복 제거, 고르지 않은 분야 입력은 버림)
    jobTitle: '기업교육 강사', lectureHistory: null, specialties: [{ field: 'PRIVACY', tag: '개인정보' }, { field: 'PRIVACY', tag: '보안' }] });
  assert.equal(profileInput(form({ feeType: 'NEGOTIABLE', feeAmount: '99' })).feeAmount, null, '협의면 금액을 보내지 않음');
  assert.equal(profileInput(form({ feeAmount: '0' })).feeAmount, 0);
});

test('profileInput rejects what the server would reject', () => {
  const bad = [
    [{ intro: '  ' }, /소개/], [{ intro: 'x'.repeat(1001) }, /1000자/], [{ fields: [] }, /강의 분야/], [{ mainTopics: 'x'.repeat(301) }, /300자/],
    [{ baseSido: '' }, /활동 지역/], [{ regions: [{ sido: '', sigungu: '중구' }] }, /출강 가능 지역/],
    [{ regions: [{ sido: 'SEOUL', sigungu: 'x'.repeat(31) }] }, /30자/], [{ feeType: '' }, /강의료 기준/],
    [{ feeAmount: '' }, /금액/], [{ feeAmount: '-1' }, /금액/], [{ feeAmount: '1.5' }, /금액/],
    [{ contactPhone: 'abc-defg' }, /전화번호 형식/], [{ contactEmail: 'no-at' }, /이메일 형식/],
    [{ jobTitle: ' ' }, /직업·활동/], [{ jobTitle: 'x'.repeat(31) }, /30자/], [{ lectureHistory: 'x'.repeat(501) }, /500자/],
    [{ specialties: { PRIVACY: 'x'.repeat(21) } }, /20자/],
    [{ specialties: { PRIVACY: Array.from({ length: 9 }, (_, i) => 't' + i).join(',') } }, /8개까지/],
  ];
  for (const [over, message] of bad) assert.throws(() => profileInput(form(over)), message, JSON.stringify(over));
  assert.throws(() => profileInput(form({ regions: [{ sido: 'SEOUL', sigungu: 'a' }, { sido: 'SEOUL', sigungu: 'b' }] }), 1), /1개까지/);
});

test('when/span/dateLabel use Korean dates without the browser time zone', () => {
  assert.equal(when('2030-01-07T10:00:00'), '1월 7일(월) 10:00');
  assert.equal(dateLabel('2030-01-13'), '1월 13일(일)');
  assert.equal(span('2030-01-07T10:00:00', '2030-01-07T12:30:00'), '1월 7일(월) 10:00~12:30');
  assert.equal(span('2030-01-07T22:00:00', '2030-01-08T01:00:00'), '1월 7일(월) 22:00 ~ 1월 8일(화) 01:00');
});
