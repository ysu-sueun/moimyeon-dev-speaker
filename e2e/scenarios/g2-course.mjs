// Group 2: class registration through the real host form (one-day / regular), invalid input at both
// the form and the API, the schedule-conflict warning, and the Atelier catalog (search, filters, views).
import { account, createCourse } from '../lib/fixtures.mjs';
import { applyUI, fillCourseForm, open, openCourse, readPanel, submitCourseForm } from '../lib/ui.mjs';

const FORM = ['frontend/src/ranked.tsx (RankedCreate)', 'frontend/src/ScheduleEditor.tsx', 'frontend/src/schedule.ts',
  'backend/src/main/java/kr/moimyeon/api/RankedRecruitment.java (create)', 'backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (create, scheduleWarnings)'];
const CATALOG = ['frontend/src/Catalog.tsx', 'frontend/src/catalogSearch.ts', 'backend/src/main/java/kr/moimyeon/api/CatalogController.java'];
const day = (d, h, m = 0) => `2030-01-${String(d).padStart(2, '0')}T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00`;
const sessionsOf = (t, course) => t.db.rows(`SELECT k.label, COUNT(r.session_no) n, GROUP_CONCAT(DATE_FORMAT(r.starts_at,'%Y-%m-%d %H:%i') ORDER BY r.starts_at) starts
  FROM course_slots s JOIN ranked_candidates k ON k.slot_id=s.id LEFT JOIN ranked_sessions r ON r.slot_id=s.id
  WHERE s.course_id=? GROUP BY s.id,k.label ORDER BY s.id`, [course]);
const countTitle = (t, title) => t.db.value('SELECT COUNT(*) FROM courses WHERE title=?', [title]).then(Number);
const api = (c, n = 1) => ({ label: c.label, minimum: c.minimum ?? 1, capacity: c.capacity ?? 3,
  sessions: c.sessions ?? Array.from({ length: n }, (_, i) => ({ startsAt: day(10 + i, 10), endsAt: day(10 + i, 11) })) });

async function hostReady(t) {
  await t.isolateQueue();
  await t.setClock(day(1, 9));
  return t.step('강사 계정 준비(가입·로그인·강사 등록)', { expect: '강사' }, () => account(t, 'host', '강사', { host: true }));
}

export default [
  {
    id: 'C01', group: 'COURSE', name: '원데이 클래스 화면 등록(후보 2개)', files: FORM,
    async run(t) {
      const host = await hostReady(t);
      const title = `[C01] 원데이 ${t.runner.runId}`;
      let created;
      await t.step('등록 폼 입력: 원데이, 후보 A(1/10 10–12시)·B(1/11 14–16시), 마감 1/5 12:00', { expect: '미리보기·확정 후 등록 201', actor: host }, async () => {
        const { page } = await fillCourseForm(t, host, { title, oneDay: true, closes: '2030-01-05T12:00', maxOpen: 2, price: 45000,
          bands: [{ label: '목요일 오전', minimum: 2, capacity: 6, anchor: '2030-01-10', start: '10:00', end: '12:00' },
            { label: '금요일 오후', minimum: 1, capacity: 4, anchor: '2030-01-11', start: '14:00', end: '16:00' }] });
        created = await submitCourseForm(page);
        t.api('POST /host/ranked-courses', created.status, 201);
        t.trackCourse(created.courseId);
      });
      await t.verify('등록 결과', async () => {
        const ui = await readPanel(await openCourse(t, host, created.courseId, { host: true }));
        t.ui('강사 화면 제목', ui.title, title);
        t.ui('강사 화면 후보', ui.candidates.map(c => c.label), ['목요일 오전', '금요일 오후']);
        const view = (await t.get(host, `/courses/${created.courseId}/ranked`)).body;
        t.api('API 후보별 회차 수', view.candidates.map(c => c.candidate.sessions.length), [1, 1]);
        t.api('API 최대 개설 반·마감', [view.maxOpen, view.closesAt.slice(0, 16)], [2, '2030-01-05T12:00']);
        t.dbCheck('ranked_sessions', (await sessionsOf(t, created.courseId)).map(r => [r.label, Number(r.n), r.starts]),
          [['목요일 오전', 1, '2030-01-10 10:00'], ['금요일 오후', 1, '2030-01-11 14:00']]);
        const db = await t.db.course(created.courseId);
        t.dbCheck('flow_version=2, 가격·주소 저장', [db.flow_version, db.address_detail], [2, 'E2E 상세주소 101호']);
      });
    },
  },
  {
    id: 'C02', group: 'COURSE', name: '정규 과정 화면 등록(매주 화·목 4회)', files: FORM,
    async run(t) {
      const host = await hostReady(t);
      const title = `[C02] 정규 ${t.runner.runId}`;
      let created;
      await t.step('등록 폼 입력: 정규, 첫 수업 1/8(화), 화·목, 총 4회, 19–21시', { expect: '등록 201', actor: host }, async () => {
        const { page } = await fillCourseForm(t, host, { title, closes: '2030-01-05T12:00', price: 120000,
          bands: [{ label: '화목 저녁반', minimum: 2, capacity: 8, anchor: '2030-01-08', days: ['화', '목'], count: 4, start: '19:00', end: '21:00' }] });
        created = await submitCourseForm(page);
        t.api('POST /host/ranked-courses', created.status, 201);
        t.trackCourse(created.courseId);
      });
      await t.verify('회차 생성 규칙', async () => {
        const expected = ['2030-01-08 19:00', '2030-01-10 19:00', '2030-01-15 19:00', '2030-01-17 19:00'];
        t.dbCheck('ranked_sessions 4회(화·목)', (await sessionsOf(t, created.courseId))[0]?.starts?.split(','), expected);
        const view = (await t.get(host, `/courses/${created.courseId}/ranked`)).body;
        t.api('API 회차 시작', view.candidates[0].candidate.sessions.map(s => s.startsAt.slice(0, 16).replace('T', ' ')), expected);
        const ui = await readPanel(await openCourse(t, host, created.courseId, { host: true }));
        t.ui('강사 화면 후보 회차 표시', ui.candidates[0]?.text, '4회', 'includes');
      });
    },
  },
  {
    id: 'C03', group: 'COURSE', name: '비정상 등록값: 화면 검증 + API 400, 마감 17:00 경계', files: FORM,
    async run(t) {
      const host = await hostReady(t);
      const base = `[C03] ${t.runner.runId}`;
      await t.step('화면: 가격 -1 입력 후 등록', { expect: '화면 검증으로 요청 없음', kind: 'error', actor: host }, async () => {
        const { page } = await fillCourseForm(t, host, { title: base + ' 음수', price: -1, oneDay: true, closes: '2030-01-05T12:00',
          bands: [{ label: 'A', minimum: 1, capacity: 3, anchor: '2030-01-10', start: '10:00', end: '11:00' }] });
        const r = await submitCourseForm(page);
        t.api('등록 요청 미발생', r.status, null);
        // dev-7 registration uses its own validation list (noValidate form) instead of the browser's.
        t.ui('화면 오류', r.alert, '공통 수강료를 0 이상의 정수로 입력해 주세요.', 'includes');
        t.dbCheck('저장 안 됨', await countTitle(t, base + ' 음수'), 0);
      });
      await t.step('화면: 최소 5명 > 정원 3명', { expect: '화면 검증으로 요청 없음 (서버 400은 아래 API 직접 호출에서 확인)', kind: 'error', actor: host }, async () => {
        const { page } = await fillCourseForm(t, host, { title: base + ' 최소초과', oneDay: true, closes: '2030-01-05T12:00',
          bands: [{ label: 'A', minimum: 5, capacity: 3, anchor: '2030-01-10', start: '10:00', end: '11:00' }] });
        const r = await submitCourseForm(page);
        t.api('등록 요청 미발생', r.status, null);
        t.ui('화면 오류', r.alert, '1번 후보는 1 ≤ 최소 인원 ≤ 정원 ≤ 50이어야 합니다.', 'includes');
        t.dbCheck('저장 안 됨', await countTitle(t, base + ' 최소초과'), 0);
      });
      await t.step('화면: 한 후보 안 회차를 겹치게 개별 수정', { expect: '편집기가 거부', kind: 'error', actor: host }, async () => {
        const { editorError } = await fillCourseForm(t, host, { title: base + ' 겹침', closes: '2030-01-05T12:00',
          bands: [{ label: 'A', minimum: 1, capacity: 3, anchor: '2030-01-08', days: ['화', '목'], count: 4, start: '10:00', end: '12:00',
            overlapEdit: { index: 1, date: '2030-01-08', start: '11:00', end: '13:00' } }] });
        t.ui('편집기 오류', editorError, '겹칩니다', 'includes');
        t.dbCheck('저장 안 됨', await countTitle(t, base + ' 겹침'), 0);
      });
      for (const [label, closes, status] of [['17:01 (거부)', '2030-01-09T17:01', 400], ['17:00 (허용)', '2030-01-09T17:00', 201]]) {
        await t.step(`화면: 첫 수업 1/10, 모집 마감 전날 ${label}`, { expect: String(status), kind: status === 400 ? 'error' : 'ok', actor: host }, async () => {
          const title = `${base} 마감 ${closes.slice(11)}`;
          const { page } = await fillCourseForm(t, host, { title, oneDay: true, closes,
            bands: [{ label: 'A', minimum: 1, capacity: 3, anchor: '2030-01-10', start: '10:00', end: '11:00' }] });
          const r = await submitCourseForm(page);
          t.api('등록 응답', r.status, status);
          if (status === 400) t.ui('화면 오류', r.alert, '모집 마감은 첫 수업 전날 18시보다 최소 1시간 빨라야 합니다.', 'includes');
          else { t.trackCourse(r.courseId); t.ui('등록 후 강사 상세로 이동', r.courseId != null, true); }
          t.dbCheck('저장 건수', await countTitle(t, title), status === 201 ? 1 : 0);
        });
      }
      const draft = extra => ({ title: base + ' API', description: 'x', category: 'DIY', region: '서울', address: '비공개', price: 1000,
        closesAt: day(5, 12), maxOpen: 1, method: 'POINTS', candidates: [api({ label: 'A' })], ...extra });
      const cases = [
        ['후보 0개', { candidates: [] }, '모집 마감, 가격 또는 개설 반 수를 확인하세요.'],
        ['후보 6개', { candidates: 'ABCDEF'.split('').map(label => api({ label })) }, '모집 마감, 가격 또는 개설 반 수를 확인하세요.'],
        ['최소 > 정원', { candidates: [api({ label: 'A', minimum: 4, capacity: 2 })] }, '반별 인원은 1~50명, 회차는 1~100개 범위에서 설정하세요.'],
        ['음수 가격', { price: -1000 }, '모집 마감, 가격 또는 개설 반 수를 확인하세요.'],
        ['후보 안 회차 겹침', { candidates: [api({ label: 'A', sessions: [{ startsAt: day(10, 10), endsAt: day(10, 12) }, { startsAt: day(10, 11), endsAt: day(10, 13) }] })] }, '한 반 안에서 회차가 겹칩니다.'],
        ['최대 개설 반 > 후보 수', { maxOpen: 2 }, '모집 마감, 가격 또는 개설 반 수를 확인하세요.'],
        ['이미 지난 마감', { closesAt: day(1, 8) }, '모집 마감, 가격 또는 개설 반 수를 확인하세요.'],
      ];
      for (const [label, extra, message] of cases) {
        await t.step(`API 직접 호출: ${label}`, { expect: '400', kind: 'error', actor: host }, async () => {
          const body = draft({ ...extra, title: `${base} API ${label}` });
          const r = await t.post(host, '/host/ranked-courses', body);
          t.api(label, [r.status, r.body?.message], [400, message]);
          t.dbCheck(`${label} 저장 안 됨`, await countTitle(t, body.title), 0);
        });
      }
    },
  },
  {
    id: 'C04', group: 'COURSE', name: '강사 기존 확정 수업과 겹치는 일정: 경고 → 취소 / 강행 등록', files: FORM,
    async run(t) {
      const host = await hostReady(t);
      const student = await t.step('수강생 준비', { expect: 'USER' }, () => account(t, 's1', '수강생'));
      const blocker = await t.step('기존 수업 등록 → 수강생 결제 → 마감 판정으로 개설 확정', { expect: '1/10 10–11시 CONFIRMED', actor: host }, async () => {
        const id = await createCourse(t, host, { title: '[C04] 기존 확정 수업', closesAt: day(1, 10),
          candidates: [{ label: 'A', minimum: 1, capacity: 2, sessions: [{ start: day(10, 10), end: day(10, 11) }] }] });
        await openCourse(t, student, id);
        await applyUI(student.page, { choices: ['A'], auto: ['A'] });
        await t.pump(1);
        await t.setClock(day(1, 10), { sweep: true });
        t.dbCheck('기존 수업 반 CONFIRMED', (await t.db.course(id)).slots[0].status, 'CONFIRMED');
        return id;
      });
      const title = `[C04] 겹치는 새 수업 ${t.runner.runId}`;
      const fill = () => fillCourseForm(t, host, { title, oneDay: true, closes: '2030-01-05T12:00',
        bands: [{ label: '겹침반', minimum: 1, capacity: 3, anchor: '2030-01-10', start: '10:30', end: '12:00' }] });
      await t.step('같은 시간대 새 수업 등록 → 경고창에서 "취소"', { expect: '경고 표시, 등록 안 됨', kind: 'error', actor: host }, async () => {
        const { page } = await fill();
        const check = page.waitForResponse(r => r.url().endsWith('/schedule-check'));
        const r = await submitCourseForm(page, { acceptWarning: false });
        const warnings = await (await check).json();
        t.api('schedule-check 경고', warnings.map(w => [w.label, w.code]), [['겹침반', 'HOST_CONFLICT']]);
        t.ui('경고창 문구', r.dialog, '기존 확정·잠정 수업과 겹칩니다', 'includes');
        t.api('등록 요청 미발생', r.status, null);
        t.dbCheck('저장 안 됨', await countTitle(t, title), 0);
      });
      await t.step('다시 등록 → 경고창에서 "확인"(강행)', { expect: '등록 201', actor: host }, async () => {
        const { page } = await fill();
        const r = await submitCourseForm(page, { acceptWarning: true });
        t.ui('경고창 표시', r.dialog, '그래도 등록할까요?', 'includes');
        t.api('강행 등록', r.status, 201);
        t.trackCourse(r.courseId);
        t.dbCheck('저장 1건, 모집 중', [await countTitle(t, title), (await t.db.course(r.courseId)).phase], [1, 'RECRUITING']);
      });
      t.trackCourse(blocker);
    },
  },
  {
    id: 'C05', group: 'COURSE', name: 'Atelier 카탈로그: 검색·탭·요일 규칙·가격·날짜·뷰 전환·마감 후보 제외', files: CATALOG,
    async run(t) {
      const host = await hostReady(t);
      const student = await t.step('수강생 준비', { expect: 'USER' }, () => account(t, 's1', '수강생'));
      const key = 'K' + t.runner.runId.replace(/\D/g, '').slice(-6);
      const s = (d, h, len = 2) => ({ start: day(d, h), end: day(d, h + len) });
      const names = { one: `${key} 원데이 향수`, reg: `${key} 정규 도자기`, part: `${key} 일부 마감`, none: `${key} 전체 무산` };
      const ids = {};
      await t.step('카탈로그용 클래스 4개 등록(API)', { expect: '4건 201', actor: host }, async () => {
        ids.part = await createCourse(t, host, { title: names.part, price: 50000, closesAt: day(1, 10), maxOpen: 2,
          candidates: [{ label: `${key}-X`, minimum: 1, capacity: 3, sessions: [s(11, 10)] }, { label: `${key}-Y`, minimum: 2, capacity: 3, sessions: [s(11, 14)] }] });
        ids.none = await createCourse(t, host, { title: names.none, price: 50000, closesAt: day(1, 10),
          candidates: [{ label: `${key}-Z`, minimum: 1, capacity: 3, sessions: [s(11, 18)] }] });
        ids.one = await createCourse(t, host, { title: names.one, price: 55000, closesAt: day(5, 12), maxOpen: 2, category: '향수',
          candidates: [{ label: `${key}-목`, minimum: 1, capacity: 3, sessions: [s(10, 10)] }, { label: `${key}-토`, minimum: 1, capacity: 3, sessions: [s(12, 14)] }] });
        ids.reg = await createCourse(t, host, { title: names.reg, price: 150000, closesAt: day(5, 12), category: '도자기',
          candidates: [{ label: `${key}-화목`, minimum: 1, capacity: 3, sessions: [s(8, 19), s(10, 19)] }] });
        t.api('등록 4건', Object.values(ids).every(Boolean), true);
      });
      await t.step('일부 마감 클래스: X만 신청 → 마감 판정 (X 개설, Y·Z 미개설)', { expect: 'X CONFIRMED, Y/Z 닫힘', actor: student }, async () => {
        await openCourse(t, student, ids.part);
        await applyUI(student.page, { choices: [`${key}-X`], auto: [`${key}-X`] });
        await t.pump(1);
        await t.setClock(day(1, 10), { sweep: true });
        const part = await t.db.course(ids.part), none = await t.db.course(ids.none);
        t.dbCheck('X/Y 반 상태', part.slots.map(x => x.status === 'CONFIRMED' ? 'OPEN' : 'CLOSED'), ['OPEN', 'CLOSED']);
        t.dbCheck('전체 무산 클래스 courses.status', none.course_status, 'CANCELLED');
      });
      const guest = await t.actor('guest', '방문자');
      const page = await open(t, guest, '/');
      const cards = async () => {
        await page.waitForTimeout(150);
        return page.locator('article.class-card').evaluateAll((els, k) => els.map(el => ({
          title: el.querySelector('h3')?.textContent.trim(), labels: [...el.querySelectorAll('.schedule-label strong')].map(x => x.textContent.trim()),
          text: el.textContent.replace(/\s+/g, ' '), badge: el.querySelector('.format-badge')?.textContent.trim(),
        })).filter(c => c.title?.startsWith(k)), key);
      };
      const titles = async () => (await cards()).map(c => c.title).sort();
      const all = Object.values(names).sort();
      const openGroup = async name => { await page.locator('section.explore').evaluate(el => el.scrollIntoView()); await page.waitForTimeout(250); const d = page.locator('details.filter-group').filter({ has: page.locator('summary', { hasText: name }) });
        if (!(await d.evaluate(el => el.open))) await d.locator('summary').click(); };
      await t.step(`검색창에 "${key}" 입력`, { expect: '4개 표시', actor: guest }, async () => {
        await page.getByLabel('클래스 검색').fill(key);
        t.ui('검색 결과', await titles(), all);
        const catalog = (await t.get(guest, '/courses/catalog')).body.filter(c => c.title.startsWith(key));
        t.api('GET /courses/catalog (공개 응답, 주소 없음)', [catalog.length, catalog.some(c => 'address' in c || 'addressDetail' in c)], [4, false]);
      });
      await t.step('마감·취소된 후보 제외 표시', { expect: 'Y 숨김, Z 클래스는 "일정 없음"', actor: guest }, async () => {
        const list = await cards();
        const part = list.find(c => c.title === names.part), none = list.find(c => c.title === names.none);
        t.ui('일부 마감 카드 후보', part?.labels, [`${key}-X`]);
        t.ui('일부 마감 카드 선택 가능 일정 수', part?.text, '선택 가능한 일정 1개', 'includes');
        t.ui('전체 무산 카드 안내', none?.text, '지금 신청할 수 있는 일정이 없습니다.', 'includes');
        t.ui('전체 무산 카드 상태', none?.text, '모집 종료', 'includes');
        const api = (await t.get(guest, '/courses/catalog')).body.find(c => c.id === ids.part);
        t.api('API는 Y 상태도 그대로 제공', api.candidates.map(c => c.status === 'CONFIRMED'), [true, false]);
      });
      await t.step('형식 탭: 원데이 / 정규 과정 / 전체', { expect: '형식별 분류', actor: guest }, async () => {
        await page.locator('.format-tabs').getByRole('button', { name: '원데이' }).click();
        t.ui('원데이 탭', await titles(), [names.one, names.part].sort());
        await page.locator('.format-tabs').getByRole('button', { name: '정규 과정' }).click();
        t.ui('정규 과정 탭', await titles(), [names.reg]);
        await page.locator('.format-tabs').getByRole('button', { name: '전체 클래스' }).click();
        t.ui('전체 탭', await titles(), all);
      });
      await t.step('가격 필터 6만원 이하', { expect: '15만원 정규 과정 제외', actor: guest }, async () => {
        await openGroup('가격');
        await page.getByLabel('최대 가격').selectOption('60000');
        t.ui('6만원 이하', await titles(), [names.none, names.one, names.part].sort());
        await page.getByLabel('최대 가격').selectOption('');
      });
      await t.step('요일 필터: 화만 → 화+목 (정규 과정은 모든 회차가 맞아야 함)', { expect: '화만: 0개 / 화+목: 정규·원데이(목 후보만)', actor: guest }, async () => {
        await openGroup('요일');
        const dayButton = d => page.locator('.weekdays').getByRole('button', { name: d, exact: true });
        await dayButton('화').click();
        t.ui('화요일만', await titles(), []);
        await dayButton('목').click();
        const list = await cards();
        t.ui('화+목', list.map(c => c.title).sort(), [names.one, names.reg].sort());
        t.ui('원데이 카드는 목요일 후보만', list.find(c => c.title === names.one)?.labels, [`${key}-목`]);
        await dayButton('화').click(); await dayButton('목').click();
      });
      await t.step('날짜 필터: 1/11 이후 시작', { expect: '1/8 시작 정규 과정 제외', actor: guest }, async () => {
        await openGroup('날짜');
        await page.getByLabel('이후 시작일').fill('2030-01-11');
        const list = await cards();
        t.ui('1/11 이후', list.map(c => c.title).sort(), [names.one, names.part].sort());
        t.ui('원데이 카드는 토요일 후보만', list.find(c => c.title === names.one)?.labels, [`${key}-토`]);
        await page.getByLabel('이후 시작일').fill('');
      });
      await t.step('뷰 전환: 리스트 → 그리드', { expect: '레이아웃 클래스·저장값 변경', actor: guest }, async () => {
        await page.locator('.view-switcher').getByRole('button', { name: '리스트' }).click();
        t.ui('리스트 뷰', await page.locator('.class-grid').getAttribute('class'), 'view-list', 'includes');
        t.ui('뷰 저장(localStorage)', await page.evaluate(() => localStorage.getItem('moimyeon-view-mode')), 'list');
        await page.locator('.view-switcher').getByRole('button', { name: '그리드' }).click();
        t.ui('그리드 뷰', await page.locator('.class-grid').getAttribute('class'), 'view-grid', 'includes');
      });
      await t.step('그리드에서 상세 일정 열기', { expect: '현재 페이지 유지, 모든 회차 표시', actor: guest }, async () => {
        const card = page.locator('article.class-card').filter({ has: page.getByRole('heading', { name: names.reg, exact: true }) });
        const url = page.url();
        await card.getByRole('button', { name: '선택 가능한 일정 1개' }).click();
        const dialog = page.getByRole('dialog', { name: '선택 가능한 일정' });
        await dialog.waitFor();
        t.ui('상세 일정 회차 수', await dialog.locator('li').count(), 2);
        t.ui('팝업을 열어도 현재 페이지 유지', page.url(), url);
        await page.keyboard.press('Escape');
        await dialog.waitFor({ state: 'hidden' });
      });
    },
  },
];
