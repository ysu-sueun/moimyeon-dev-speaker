// Group 2 (8a): 강사 섭외 흐름. 요구서 7장 Visual E2E P0 다섯 가지 + 7a·7b 보고에서 미룬 두 순서.
// 모든 시나리오는 서버 시계를 2031-03-03(월) 09:00에 고정하고 시작한다. 요청 가능 첫날은 3일 뒤인 3/6이다.
// 검색 결과가 이전 실행의 데이터와 섞이지 않도록 강의 지역을 '울산 + 실행마다 다른 시/군/구'로 둔다.
import { account, bookingInstructor, requestBody } from '../lib/fixtures.mjs';
import { loginUI, open, signupUI } from '../lib/ui.mjs';

const START = '2031-03-03T09:00:00';
const MON = '2031-03-10';            // 월요일
const NEXT_MON = '2031-03-17';
const FILES = {
  host: ['frontend/src/Host.tsx', 'frontend/src/instructor.ts', 'backend/src/main/java/kr/moimyeon/api/InstructorController.java'],
  client: ['frontend/src/Client.tsx', 'frontend/src/client.ts', 'backend/src/main/java/kr/moimyeon/api/BookingRequestController.java'],
  respond: ['frontend/src/Host.tsx', 'backend/src/main/java/kr/moimyeon/api/ReceivedRequestController.java'],
  sweep: ['backend/src/main/java/kr/moimyeon/booking/BookingSweeper.java', 'frontend/src/Client.tsx'],
};
const area = t => `E2E-${t.id}-${t.runner.runId}`;   // 시나리오·실행마다 다른 시/군/구(30자 이내)
const venue = t => ({ sido: 'ULSAN', sigungu: area(t) });

const mainText = page => page.locator('main').innerText();
const waitApi = (page, pred) => {
  const waiting = page.waitForResponse(r => r.url().includes('/api/') && pred(r), { timeout: 10000 });
  waiting.catch(() => {});   // 앞 단계가 실패해 기다리지 않게 된 약속이 실행기를 멈추지 않게 한다(실패는 await 한 곳에서 보고)
  return waiting;
};
const history = (t, type, id) => t.db.rows(
  'SELECT from_status, to_status, reason, actor_type FROM booking_status_history WHERE entity_type=? AND entity_id=? ORDER BY id', [type, id]);

// 결정 021: speaker-app 화면. 분야·출강 지역·시/군/구는 고르는 즉시 검색하고, 날짜·시간은 "강사 검색" 버튼으로 찾는다.
const results = page => page.locator('.search-results');
async function searchDone(page, done) {
  await done;
  await results(page).waitFor();
}
async function search(t, actor, { field, date, start, end }) {
  const page = await open(t, actor, '/');
  if (field) await searchDone(page, (async () => {
    const done = waitApi(page, r => r.url().includes(`field=${field}`));
    await page.getByLabel('강의 분야').selectOption(field);
    return done;
  })());
  let done = waitApi(page, r => r.url().includes('sido=ULSAN'));
  await page.getByLabel('출강 지역').selectOption('ULSAN');
  await searchDone(page, done);
  done = waitApi(page, r => r.url().includes('sigungu='));
  await page.getByLabel('시/군/구', { exact: true }).fill(area(t));
  await page.getByLabel('시/군/구', { exact: true }).press('Enter');
  await searchDone(page, done);
  await page.getByLabel('희망 출강일').fill(date);
  if (start) {
    await page.getByText('희망 시간으로도 검색').click();
    await page.getByLabel('희망 시작 시간').selectOption(start);
    await page.getByLabel('희망 종료 시간').selectOption(end);
  }
  done = waitApi(page, r => r.url().includes(`date=${date}`));
  await page.getByRole('button', { name: '강사 검색', exact: true }).click();
  await searchDone(page, done);
  return page;
}
const cardNames = page => page.locator('.instructor-cards h3').allTextContents();
/** 강사 상세는 검색 화면 위의 대화상자다(결정 021 N). 뒤의 검색 칸과 섞이지 않게 대화상자 안에서만 찾는다. */
const dialog = page => page.locator('dialog[open]');
// select 를 감싼 label 은 접근 이름에 고른 값까지 들어가므로 select 는 exact 없이 찾는다.
const options = locator => locator.locator('option').evaluateAll(list => list.map(o => o.value));

async function fillRequestForm(page, org, sigungu) {
  const d = dialog(page);
  await d.getByLabel('기관·단체명').fill(org);
  await d.getByLabel('강의 주제', { exact: true }).fill(`${org} 개인정보 교육`);
  await d.getByLabel('교육 대상').fill('전 직원');
  await d.getByLabel('예상 인원(명)').fill('40');
  await d.getByLabel('시/도').selectOption('ULSAN');
  await d.getByLabel('시/군/구', { exact: true }).fill(sigungu);
  await d.getByLabel('상세 주소').fill('E2E로 1 대강당');
}

/** 희망 일정은 하나(결정 021 D): 그날 달력에서 시작·종료를 고르면 그것이 요청할 시간이다. */
async function pickTime(page, start, end) {
  await dialog(page).getByLabel('희망 시작 시간').selectOption(start);
  await dialog(page).getByLabel('희망 종료 시간').selectOption(end);
}

export default [
  {
    id: 'B01', group: 'BOOK', name: '강사: 가입 → 강사 프로필 등록 → 가능 일정 등록 → 외부 일정 등록 (화면)', files: FILES.host,
    async run(t) {
      await t.setClock(START);
      const host = await t.actor('host', '새 강사');
      const email = t.email('host');
      await t.step('회원가입 화면에서 가입 후 로그인', { expect: '201 → 204', actor: host }, async () => {
        const r = await signupUI(t, host, { name: 'B01 강사', phone: '010-4100-2000', email, password: t.password });
        t.api('POST /auth/signup', r?.status(), 201);
        t.api('POST /auth/login', (await loginUI(t, host, email)).status(), 204);
      });
      const page = host.page;
      await t.step('강사 공간 → 강사 프로필 입력(분야·지역·강의료) 후 "강사로 등록"', { expect: '200 + 역할 HOST + 헤더에 강사 공간', actor: host }, async () => {
        await open(t, host, '/host/profile');
        await page.getByLabel('소개').fill('공공기관 개인정보 보호 교육 강사입니다. (E2E)');
        await page.getByRole('checkbox', { name: '개인정보 보호' }).check();
        await page.getByLabel('직업·활동').fill('법정의무교육 강사');
        await page.getByLabel('대표 강의', { exact: true }).fill('개인정보 보호 법정 의무교육');
        await page.getByLabel('개인정보 보호 세부 분야').fill('개인정보 처리, 정보 보안');
        await page.getByLabel('약력', { exact: true }).fill('공공기관 출강 50회');
        await page.getByLabel('활동 지역 시/도').selectOption('ULSAN');
        await page.getByLabel('출강 지역 1 시/도').selectOption('ULSAN');
        await page.getByLabel('출강 지역 1 시/군/구').fill(area(t));
        await page.getByRole('radio', { name: '협의' }).check();
        t.ui('연락처 기본값 = 계정 전화·이메일', [await page.getByLabel('전화번호').inputValue(), await page.getByLabel('이메일').inputValue()],
          ['010-4100-2000', email]);
        const saved = waitApi(page, r => r.url().endsWith('/api/me/instructor-profile') && r.request().method() === 'PUT');
        await page.getByRole('button', { name: '강사로 등록' }).click();
        t.api('PUT /me/instructor-profile', (await saved).status(), 200);
        await page.getByRole('link', { name: '강사 공간', exact: true }).waitFor();
        t.ui('등록 안내 문구', await page.locator('.host-profile [role=status]').innerText(), '강사 프로필을 등록했습니다', 'includes');
        t.api('GET /me role', (await t.get(host, '/me')).body?.role, 'HOST');
        const id = await t.db.userId(email);
        host.id = id;
        t.dbCheck('users.role = HOST', (await t.db.userByEmail(email))?.role, 'HOST');
        t.dbCheck('instructor_fields', (await t.db.rows('SELECT field_code FROM instructor_fields WHERE user_id=?', [id])).map(r => r.field_code), ['PRIVACY']);
        t.dbCheck('직업·활동 (결정 021 G)', (await t.db.one('SELECT job_title FROM instructor_profiles WHERE user_id=?', [id]))?.job_title, '법정의무교육 강사');
        t.dbCheck('세부 분야 (결정 021 H)', (await t.db.rows('SELECT field_code, tag FROM instructor_specialties WHERE user_id=? ORDER BY tag', [id])).map(r => [r.field_code, r.tag]),
          [['PRIVACY', '개인정보 처리'], ['PRIVACY', '정보 보안']]);
        t.dbCheck('instructor_regions', (await t.db.rows('SELECT sido, sigungu FROM instructor_regions WHERE user_id=?', [id])).map(r => [r.sido, r.sigungu]),
          [['ULSAN', area(t)]]);
      });
      await t.step('내 일정 → 월 09:00~18:00, 화 13:00~17:00 추가 후 "가능 시간 저장"', { expect: '200 + availability_rules 2행', actor: host }, async () => {
        await open(t, host, '/host');
        await page.getByRole('button', { name: '월요일 시간 추가' }).click();
        await page.getByRole('button', { name: '화요일 시간 추가' }).click();
        const tue = page.locator('[aria-label="화요일 가능 시간"]');
        await tue.getByLabel('시작 시간').fill('13:00');
        await tue.getByLabel('종료 시간').fill('17:00');
        const saved = waitApi(page, r => r.url().endsWith('/api/me/availability') && r.request().method() === 'PUT');
        await page.getByRole('button', { name: '가능 시간 저장' }).click();
        t.api('PUT /me/availability', (await saved).status(), 200);
        t.dbCheck('availability_rules', (await t.db.rows('SELECT weekday, start_time, end_time FROM availability_rules WHERE user_id=? ORDER BY weekday', [host.id]))
          .map(r => [r.weekday, r.start_time, r.end_time]), [[1, '09:00:00', '18:00:00'], [2, '13:00:00', '17:00:00']]);
        await page.locator('button[aria-label^="3월 10일(월)"]').click();
        t.ui('3/10 달력 칸', await page.locator('button[aria-label^="3월 10일(월)"]').getAttribute('aria-label'), '3월 10일(월) 요청 가능');
      });
      await t.step('3/10 13:00~15:00 외부 강의 등록', { expect: '201 + 그날 요청 받을 수 있는 시간에서 앞뒤 30분 여유까지 빠짐', actor: host }, async () => {
        await page.getByLabel('시작', { exact: true }).fill(`${MON}T13:00`);
        await page.getByLabel('종료', { exact: true }).fill(`${MON}T15:00`);
        await page.getByLabel('메모 (선택)').fill('다른 경로로 잡힌 강의');
        const saved = waitApi(page, r => r.url().endsWith('/api/me/schedule-blocks') && r.request().method() === 'POST');
        await page.getByRole('button', { name: '외부 일정 등록' }).click();
        t.api('POST /me/schedule-blocks', (await saved).status(), 201);
        await page.locator('.block-form [role=status]').waitFor();
        const panel = page.locator('section[aria-label="선택한 날짜"]');
        await panel.getByText('외부 강의 3월 10일(월) 13:00~15:00').waitFor();
        t.ui('요청 받을 수 있는 시간', await panel.locator('dd').nth(1).innerText(), '09:00~12:30, 15:30~18:00');
        const cal = await t.get(host, `/instructors/${host.id}/calendar?from=${MON}&to=${MON}`);
        t.api('공개 달력 3/10 가능 구간', cal.body?.days?.[0]?.windows, [{ start: '09:00', end: '12:30' }, { start: '15:30', end: '18:00' }]);
        t.dbCheck('schedule_blocks', (await t.db.rows('SELECT kind, starts_at, ends_at FROM schedule_blocks WHERE user_id=?', [host.id]))
          .map(r => [r.kind, r.starts_at.slice(0, 16), r.ends_at.slice(0, 16)]), [['EXTERNAL_LECTURE', `${MON} 13:00`, `${MON} 15:00`]]);
      });
    },
  },
  {
    id: 'B02', group: 'BOOK', name: '섭외자: 분야·지역·날짜로 찾기 → 상세 가능 시간 → 불가 시간 선택 불가 → 요청 보내기', files: FILES.client,
    async run(t) {
      await t.setClock(START);
      const [a, b, c] = await t.step('강사 3명 준비(API): 가능 / 분야 다름 / 그날 종일 막힘', { expect: '모두 같은 지역, 월 09~18' }, async () => [
        await bookingInstructor(t, 'a', 'B02 가능 강사', { sigungu: area(t), blocks: [{ startsAt: `${MON}T13:00`, endsAt: `${MON}T15:00` }] }),
        await bookingInstructor(t, 'b', 'B02 리더십 강사', { sigungu: area(t), fields: ['LEADERSHIP'] }),
        await bookingInstructor(t, 'c', 'B02 종일 막힌 강사', { sigungu: area(t), blocks: [{ kind: 'PERSONAL', startsAt: `${MON}T08:00`, endsAt: `${MON}T19:00` }] }),
      ]);
      const client = await account(t, 'client', 'B02 섭외자');
      await t.step('강사 찾기: 개인정보 보호 · 울산 · 3/10', { expect: '가능 강사 1명만', actor: client }, async () => {
        const page = await search(t, client, { field: 'PRIVACY', date: MON });
        t.ui('검색 결과 강사', await cardNames(page), ['B02 가능 강사']);
        t.ui('카드의 그날 가능 시간', await page.locator('.instructor-cards .available').innerText(), '09:00~12:30, 15:30~18:00', 'includes');
        const api = await t.get(client, `/instructors?field=PRIVACY&sido=ULSAN&sigungu=${encodeURIComponent(area(t))}&date=${MON}`);
        t.api('GET /instructors 결과', api.body?.items?.map(i => i.userId), [a.id]);
        t.dbCheck('분야가 다른 강사(b)', (await t.db.rows('SELECT field_code FROM instructor_fields WHERE user_id=?', [b.id])).map(r => r.field_code), ['LEADERSHIP']);
        t.dbCheck('종일 막힌 강사(c)의 3/10 개인 일정', Number(await t.db.value(
          'SELECT COUNT(*) FROM schedule_blocks WHERE user_id=? AND starts_at<=? AND ends_at>=?', [c.id, `${MON} 09:00`, `${MON} 18:00`])), 1);
      });
      await t.step('시간대 13:00~14:00으로 다시 찾기(외부 강의 시간)', { expect: '결과 없음', actor: client }, async () => {
        const page = await search(t, client, { field: 'PRIVACY', date: MON, start: '13:00', end: '14:00' });
        t.ui('검색 결과 없음', await page.locator('.search-results').innerText(), '조건에 맞는 강사가 없습니다', 'includes');
      });
      let page;
      await t.step('강사 상세: 3/10 가능 시간과 선택 목록 확인', { expect: '막힌 시간(12:30~15:30)은 목록에 없음', actor: client }, async () => {
        page = await open(t, client, `/instructors/${a.id}?date=${MON}`);
        await page.locator('.pick-time').waitFor();
        t.ui('3/10 달력 칸 누를 수 있음', await page.locator('button[aria-label="3월 10일(월) 가능"]').isEnabled(), true);
        t.ui('3/11(화, 쉬는 날) 누를 수 없음', await page.locator('button[aria-label="3월 11일(화) 불가"]').isDisabled(), true);
        t.ui('3/5(요청 마감 지남) 누를 수 없음', await page.locator('button[aria-label="3월 5일(수) 불가"]').isDisabled(), true);
        t.ui('그날 가능한 시간', await page.locator('.pick-time h3').innerText(), '09:00~12:30, 15:30~18:00', 'includes');
        t.ui('시작 목록', await options(dialog(page).getByLabel('희망 시작 시간')),
          ['09:00', '09:30', '10:00', '10:30', '11:00', '11:30', '12:00', '15:30', '16:00', '16:30', '17:00', '17:30']);
        await dialog(page).getByLabel('희망 시작 시간').selectOption('12:00');
        t.ui('12:00 시작의 종료 목록', await options(dialog(page).getByLabel('희망 종료 시간')), ['12:30']);
      });
      await t.step('막힌 시간(13:30~14:30)으로 API 직접 요청', { expect: '409 + 1순위 이유, 요청 행 없음', kind: 'error', actor: client }, async () => {
        const r = await t.post(client, '/booking-requests', requestBody(a.id, 'B02 우회 시도', [[`${MON}T13:30`, `${MON}T14:30`]], venue(t)));
        t.api('409 + 1순위 충돌', [r.status, r.body?.conflicts?.[0]?.rank], [409, 1]);
        t.dbCheck('요청 행 없음', Number(await t.db.value('SELECT COUNT(*) FROM booking_requests WHERE client_id=?', [await t.db.userId(client.email)])), 0);
      });
      await t.step('희망 일정 2개를 API로 직접 요청', { expect: '400 (결정 021 D: 희망 일정은 1개), 요청 행 없음', kind: 'error', actor: client }, async () => {
        const r = await t.post(client, '/booking-requests', requestBody(a.id, 'B02 두 개 시도',
          [[`${MON}T10:00`, `${MON}T12:00`], [`${MON}T16:00`, `${MON}T18:00`]], venue(t)));
        t.api('400 + 안내', [r.status, r.body?.message], [400, '희망 일정은 1개까지 고를 수 있습니다.']);
        t.dbCheck('요청 행 없음', Number(await t.db.value('SELECT COUNT(*) FROM booking_requests WHERE client_id=?', [await t.db.userId(client.email)])), 0);
      });
      await t.step('희망 일정 10:00~12:00 고른 뒤 요청서 작성·보내기', { expect: '201 → 보낸 요청 상세(응답 대기)', actor: client }, async () => {
        await pickTime(page, '10:00', '12:00');
        t.ui('요청서의 희망 일정', await dialog(page).locator('.request-form .slot-chip').innerText(), '3월 10일(월) 10:00~12:00');
        await fillRequestForm(page, 'B02 울산 구청', area(t));
        const sent = waitApi(page, r => r.url().endsWith('/api/booking-requests') && r.request().method() === 'POST');
        await page.getByRole('button', { name: '섭외 요청 보내기' }).click();
        const response = await sent;
        t.api('POST /booking-requests', response.status(), 201);
        const id = (await response.json()).id;
        await page.waitForURL(url => url.hash === `#/requests/${id}`);
        await page.locator('.request-detail h1').waitFor();
        t.ui('상세 제목·상태', await page.locator('.request-detail h1').innerText(), '응답 대기', 'includes');
        const detail = await t.get(client, `/me/booking-requests/${id}`);
        t.api('상태·희망 일정·연락처 비공개', [detail.body?.status, detail.body?.slots?.length, detail.body?.instructorContact ?? null], ['PENDING', 1, null]);
        t.dbCheck('booking_requests', (await t.db.one('SELECT status, instructor_id FROM booking_requests WHERE id=?', [id])), { status: 'PENDING', instructor_id: a.id });
        t.dbCheck('희망 일정 1행 (순위·시각)', (await t.db.rows('SELECT preference_rank, starts_at, status FROM booking_request_slots WHERE request_id=? ORDER BY preference_rank', [id]))
          .map(r => [r.preference_rank, r.starts_at.slice(0, 16), r.status]), [[1, `${MON} 10:00`, 'OPEN']]);
        t.dbCheck('요청 이력 1행', (await history(t, 'REQUEST', id)).map(h => [h.from_status, h.to_status, h.actor_type]), [[null, 'PENDING', 'CLIENT']]);
      });
    },
  },
  {
    id: 'B03', group: 'BOOK', name: '강사: 다른 요청을 본 뒤 요청함에서 수락 → 강사 달력 기록 → 섭외자 화면에 확정·연락처', files: FILES.respond,
    async run(t) {
      await t.setClock(START);
      const host = await bookingInstructor(t, 'host', 'B03 강사', { sigungu: area(t) });
      const c1 = await account(t, 'c1', 'B03 섭외자 1');
      const c2 = await account(t, 'c2', 'B03 섭외자 2');
      const [r1, r2] = await t.step('섭외자 2명이 서로 다른 날 요청(API)', { expect: '201 두 번' }, async () => {
        const x = await t.post(c1, '/booking-requests', requestBody(host.id, 'B03 기관 하나', [[`${MON}T10:00`, `${MON}T12:00`]], venue(t)));
        const y = await t.post(c2, '/booking-requests', requestBody(host.id, 'B03 기관 둘', [[`${NEXT_MON}T10:00`, `${NEXT_MON}T12:00`]], venue(t)));
        t.api('요청 생성', [x.status, y.status], [201, 201]);
        t.api('확정 전 섭외자 응답에 강사 연락처 없음', (await t.get(c1, `/me/booking-requests/${x.body.id}`)).body?.instructorContact ?? null, null);
        return [x.body.id, y.body.id];
      });
      const page = host.page;
      await t.step('받은 요청 → "기관 둘" 상세를 연 채 주소를 "기관 하나" 상세로 바꿈', { expect: '7a 버그 재현 순서', actor: host }, async () => {
        await open(t, host, '/host/requests');
        await page.getByRole('link', { name: /B03 기관 둘/ }).click();
        await page.locator('.request-detail h2', { hasText: 'B03 기관 둘' }).waitFor();
        await page.getByRole('radio', { name: /3월 17일\(월\) 10:00~12:00/ }).waitFor();
        // 목록을 거치면 화면이 새로 만들어져 7a 버그가 안 드러난다. 받은 알림 링크를 붙여 넣은 것처럼 같은 탭에서 주소만 바꾼다.
        await page.evaluate(hash => { location.hash = hash; }, `#/host/requests/${r1}`);
        await page.locator('.request-detail h2', { hasText: 'B03 기관 하나' }).waitFor();
        t.ui('고른 희망 일정 = 이 요청의 1순위', await page.getByRole('radio').first().isChecked(), true);
      });
      await t.step('"이 일정으로 수락"', { expect: '200 + 확정 안내', actor: host }, async () => {
        const accepted = waitApi(page, r => r.url().endsWith(`/received-requests/${r1}/accept`));
        await page.getByRole('button', { name: '이 일정으로 수락' }).click();
        t.api('POST accept', (await accepted).status(), 200);
        t.ui('확정 안내', await page.locator('.request-detail [role=status]').innerText(), '확정했습니다', 'includes');
        t.dbCheck('bookings 1행', (await t.db.rows('SELECT request_id, status, starts_at FROM bookings WHERE instructor_id=?', [host.id]))
          .map(r => [r.request_id, r.status, r.starts_at.slice(0, 16)]), [[r1, 'CONFIRMED', `${MON} 10:00`]]);
        t.dbCheck('요청 이력: 생성 → 확정 (정확히 2행)', (await history(t, 'REQUEST', r1)).map(h => h.to_status), ['PENDING', 'ACCEPTED']);
        t.dbCheck('다른 날 요청(기관 둘)은 그대로 응답 대기', await t.db.value('SELECT status FROM booking_requests WHERE id=?', [r2]), 'PENDING');
      });
      await t.step('내 일정 달력 3/10', { expect: '확정 1건 + 패널에 확정 강의', actor: host }, async () => {
        await open(t, host, '/host');
        const day = page.locator('button[aria-label^="3월 10일(월)"]');
        t.ui('달력 칸', await day.getAttribute('aria-label'), '3월 10일(월) 확정 1건');
        await day.click();
        t.ui('패널의 확정 강의', await page.locator('section[aria-label="선택한 날짜"]').innerText(), '3월 10일(월) 10:00~12:00 · 확정', 'includes');
        const own = await t.get(host, `/me/schedule?from=${MON}&to=${MON}`);
        t.api('GET /me/schedule bookings', own.body?.bookings?.map(b => [b.startsAt.slice(0, 16), b.status]), [[`${MON}T10:00`, 'CONFIRMED']]);
      });
      await t.step('섭외자 1: 보낸 요청 상세', { expect: '확정 + 강사 연락처', actor: c1 }, async () => {
        const p = await open(t, c1, `/requests/${r1}`);
        await p.locator('section[aria-label="확정 정보"]').waitFor();
        const text = await p.locator('section[aria-label="확정 정보"]').innerText();
        t.ui('확정 시간', text, '3월 10일(월) 10:00~12:00', 'includes');
        t.ui('강사 연락처', text, host.contactPhone, 'includes');
        t.api('확정 섭외자에게만 연락처', [(await t.get(c1, `/me/booking-requests/${r1}`)).body?.instructorContact?.phone,
          (await t.get(c2, `/me/booking-requests/${r2}`)).body?.instructorContact ?? null], [host.contactPhone, null]);
      });
    },
  },
  {
    id: 'B04', group: 'BOOK', name: '같은 시간 요청 2건 → 1건 수락 → 다른 건은 "자동 마감" + 다른 강사 찾기', files: FILES.respond.concat(FILES.client),
    async run(t) {
      await t.setClock(START);
      const host = await bookingInstructor(t, 'host', 'B04 강사', { sigungu: area(t) });
      const other = await bookingInstructor(t, 'other', 'B04 다른 강사', { sigungu: area(t) });
      const c1 = await account(t, 'c1', 'B04 섭외자 1');
      const c2 = await account(t, 'c2', 'B04 섭외자 2');
      const [r1, r2] = await t.step('두 섭외자가 같은 강사에게 3/10 10:00~12:00 요청(API)', { expect: '둘 다 201 (요청 단계 선점 없음)' }, async () => {
        const x = await t.post(c1, '/booking-requests', requestBody(host.id, 'B04 먼저 확정될 기관', [[`${MON}T10:00`, `${MON}T12:00`]], venue(t)));
        const y = await t.post(c2, '/booking-requests', requestBody(host.id, 'B04 마감될 기관', [[`${MON}T10:30`, `${MON}T12:30`]], venue(t)));
        t.api('요청 생성', [x.status, y.status], [201, 201]);
        return [x.body.id, y.body.id];
      });
      await t.step('강사가 "먼저 확정될 기관" 요청을 수락(화면)', { expect: '200', actor: host }, async () => {
        const page = await open(t, host, `/host/requests/${r1}`);
        const accepted = waitApi(page, r => r.url().endsWith(`/received-requests/${r1}/accept`));
        await page.getByRole('button', { name: '이 일정으로 수락' }).click();
        t.api('POST accept', (await accepted).status(), 200);
        t.dbCheck('겹치는 요청 자동 마감', await t.db.value('SELECT status FROM booking_requests WHERE id=?', [r2]), 'CLOSED_BY_CONFLICT');
        const last = (await history(t, 'REQUEST', r2)).at(-1);
        t.dbCheck('마감 이력(사유 기록)', [last?.from_status, last?.to_status, !!last?.reason], ['PENDING', 'CLOSED_BY_CONFLICT', true]);
        t.dbCheck('이 강사 확정 1건', Number(await t.db.value("SELECT COUNT(*) FROM bookings WHERE instructor_id=? AND status<>'CANCELLED'", [host.id])), 1);
      });
      let link;
      await t.step('섭외자 2: 보낸 요청 상세', { expect: '"자동 마감" + 이유 + 다른 강사 찾기 링크', actor: c2 }, async () => {
        const page = await open(t, c2, `/requests/${r2}`);
        await page.locator('.request-detail h1').waitFor();
        t.ui('상태 배지', await page.locator('.request-detail h1 .badge').innerText(), '자동 마감');
        t.ui('마감 이유', await page.locator('.request-detail .reason').innerText(), '강사가 같은 시간의 다른 강의를 확정했습니다.');
        link = page.getByRole('link', { name: '3월 10일(월) 10:30~12:30에 가능한 다른 강사 찾기' });
        t.ui('다른 강사 찾기 링크', await link.getAttribute('href'),
          `#/?sido=ULSAN&sigungu=${encodeURIComponent(area(t))}&date=${MON}&start=10%3A30&end=12%3A30`);
        const detail = await t.get(c2, `/me/booking-requests/${r2}`);
        t.api('상태·이유', [detail.body?.status, detail.body?.statusReason], ['CLOSED_BY_CONFLICT', '강사가 같은 시간의 다른 강의를 확정했습니다.']);
      });
      await t.step('"다른 강사 찾기" 클릭', { expect: '같은 조건 검색, 확정된 강사는 빠지고 다른 강사만', actor: c2 }, async () => {
        const page = c2.page;
        const done = waitApi(page, r => r.url().includes('/api/instructors?'));
        await link.click();
        await searchDone(page, done);
        t.ui('검색 조건 유지', await page.evaluate(() => [...document.querySelectorAll('.finder input, .finder select, .filters select, .filters input')].map(e => e.value)),
          ['', MON, '10:30', '12:30', '', 'ULSAN', area(t)]);
        t.ui('검색 결과', await cardNames(page), ['B04 다른 강사']);
        const api = await t.get(c2, `/instructors?sido=ULSAN&sigungu=${encodeURIComponent(area(t))}&date=${MON}&start=10:30&end=12:30`);
        t.api('GET /instructors', api.body?.items?.map(i => i.userId), [other.id]);
      });
    },
  },
  {
    id: 'B05', group: 'BOOK', name: '응답 기한 경과(시계 조작 + 만료 처리) → 양쪽 화면에 만료', files: FILES.sweep,
    async run(t) {
      await t.setClock(START);
      const host = await bookingInstructor(t, 'host', 'B05 강사', { sigungu: area(t) });
      const client = await account(t, 'client', 'B05 섭외자');
      const id = await t.step('섭외 요청(API)', { expect: '응답 기한 = 보낸 시각 + 48시간' }, async () => {
        const r = await t.post(client, '/booking-requests', requestBody(host.id, 'B05 기한 지날 기관', [[`${MON}T10:00`, `${MON}T12:00`]], venue(t)));
        t.api('요청 생성·기한', [r.status, r.body?.responseDueAt?.slice(0, 16)], [201, '2031-03-05T09:00']);
        return r.body.id;
      });
      await t.step('섭외자 화면: 응답 대기와 기한', { expect: '3월 5일(수) 09:00까지', actor: client }, async () => {
        const page = await open(t, client, `/requests/${id}`);
        await page.locator('section[aria-label="응답 대기"]').waitFor();
        t.ui('기한 표시', await page.locator('section[aria-label="응답 대기"]').innerText(), '3월 5일(수) 09:00까지', 'includes');
      });
      await t.step('시계를 48시간 1분 앞으로 → 만료 처리 실행', { expect: 'EXPIRED + SYSTEM 이력' }, async () => {
        await t.advance({ hours: 48, minutes: 1 });
        const result = await t.control.sweep();
        t.api('만료 처리 결과', result.expired, 1, 'gte');
        t.dbCheck('요청 상태', await t.db.value('SELECT status FROM booking_requests WHERE id=?', [id]), 'EXPIRED');
        const last = (await history(t, 'REQUEST', id)).at(-1);
        t.dbCheck('만료 이력', [last?.from_status, last?.to_status, last?.actor_type], ['PENDING', 'EXPIRED', 'SYSTEM']);
        t.dbCheck('희망 일정 해제', (await t.db.rows('SELECT status FROM booking_request_slots WHERE request_id=?', [id])).map(r => r.status), ['RELEASED']);
      });
      await t.step('섭외자 화면 다시 열기', { expect: '"만료" + 이유 + 다른 강사 찾기', actor: client }, async () => {
        const page = await open(t, client, `/requests/${id}`);
        await page.locator('.request-detail h1').waitFor();
        t.ui('상태 배지', await page.locator('.request-detail h1 .badge').innerText(), '만료');
        t.ui('이유', await page.locator('.request-detail .reason').innerText(), '응답 기한이 지났습니다.');
        t.ui('다른 강사 찾기 링크', await page.locator('section[aria-label="다른 강사 찾기"] a').count(), 1);
        t.api('GET 상세', (await t.get(client, `/me/booking-requests/${id}`)).body?.status, 'EXPIRED');
      });
      await t.step('강사 화면: 받은 요청 → 지난 요청', { expect: '만료로 표시, 응답 필요 탭에는 없음', actor: host }, async () => {
        const loaded = waitApi(host.page, r => r.url().includes('/api/me/received-requests'));
        const page = await open(t, host, '/host/requests');
        await loaded;
        await page.locator('.inbox [role=status]').waitFor({ state: 'detached' });
        t.ui('응답 필요 탭에 없음', await page.locator('.inbox').innerText(), 'B05 기한 지날 기관', 'notIncludes');
        await page.getByRole('tab', { name: '지난 요청' }).click();
        const item = page.locator('.request-list li', { hasText: 'B05 기한 지날 기관' });
        await item.waitFor();
        t.ui('지난 요청의 상태', await item.locator('.badge').innerText(), '만료');
        t.api('강사 GET 상세', (await t.get(host, `/me/received-requests/${id}`)).body?.status, 'EXPIRED');
      });
    },
  },
  {
    id: 'B06', group: 'BOOK', name: '상세를 연 사이 강사 일정이 막힘 → 보내기 409(희망 일정별 이유) → 달력 다시 읽음', files: FILES.client,
    async run(t) {
      await t.setClock(START);
      const host = await bookingInstructor(t, 'host', 'B06 강사', { sigungu: area(t) });
      const client = await account(t, 'client', 'B06 섭외자');
      const page = client.page;
      await t.step('섭외자: 상세에서 3/10 10:00~12:00 고르고 요청서 작성', { expect: '아직 보내지 않음', actor: client }, async () => {
        await open(t, client, `/instructors/${host.id}?date=${MON}`);
        await page.locator('.pick-time').waitFor();
        t.ui('그날 가능한 시간', await page.locator('.pick-time h3').innerText(), '09:00~18:00', 'includes');
        await pickTime(page, '10:00', '12:00');
        await fillRequestForm(page, 'B06 늦은 기관', area(t));
      });
      await t.step('그사이 강사가 3/10 09:30~11:00 외부 강의 등록(API)', { expect: '201', actor: host }, async () => {
        const r = await t.post(host, '/me/schedule-blocks', { kind: 'EXTERNAL_LECTURE', startsAt: `${MON}T09:30`, endsAt: `${MON}T11:00`, memo: null });
        t.api('POST /me/schedule-blocks', r.status, 201);
      });
      await t.step('섭외자: "섭외 요청 보내기"', { expect: '409 + 1순위 이유 + 달력 다시 읽음, 요청 행 없음', kind: 'error', actor: client }, async () => {
        const sent = waitApi(page, r => r.url().endsWith('/api/booking-requests') && r.request().method() === 'POST');
        const reread = waitApi(page, r => r.url().includes(`/api/instructors/${host.id}/calendar`));
        await page.getByRole('button', { name: '섭외 요청 보내기' }).click();
        const response = await sent;
        t.api('POST /booking-requests', response.status(), 409);
        const body = await response.json();
        t.api('충돌 희망 일정', body.conflicts?.map(c => c.rank), [1]);
        await reread;
        const problem = page.locator('.request-form .problem');
        await problem.waitFor();
        t.ui('오류 문구', await problem.innerText(), '선택한 희망 일정 중 요청할 수 없는 시간이 있습니다', 'includes');
        t.ui('희망 일정별 이유', await problem.innerText(), '1순위 3월 10일(월) 10:00~12:00', 'includes');
        await page.locator('.pick-time h3', { hasText: '11:30~18:00' }).waitFor();
        t.ui('다시 읽은 그날 가능 시간', await page.locator('.pick-time h3').innerText(), '3월 10일(월) 요청 가능 시간: 11:30~18:00');
        t.ui('시작 목록이 새 구간으로 맞춰짐', (await options(dialog(page).getByLabel('희망 시작 시간')))[0], '11:30');
        t.ui('종료 목록이 비지 않음', (await options(dialog(page).getByLabel('희망 종료 시간'))).length, 1, 'gte');
        t.dbCheck('요청 행 없음', Number(await t.db.value('SELECT COUNT(*) FROM booking_requests WHERE client_id=?', [await t.db.userId(client.email)])), 0);
      });
    },
  },
];
