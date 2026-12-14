// Group 1: accounts, sessions, roles and permissions, CSRF, and who may see the detailed address.
import { account, createCourse } from '../lib/fixtures.mjs';
import { CREATE_HEADING, applyUI, cancelUI, loginUI, logoutUI, open, openCourse, readPanel, signupUI } from '../lib/ui.mjs';

const ACCOUNT = ['backend/src/main/java/kr/moimyeon/api/AccountController.java', 'backend/src/main/java/kr/moimyeon/api/SecurityConfig.java', 'frontend/src/main.tsx (Login)'];
const COURSE = ['backend/src/main/java/kr/moimyeon/api/CourseController.java', 'backend/src/main/java/kr/moimyeon/api/RankedRecruitment.java (requireHost)'];
const day = (d, h) => `2030-01-${String(d).padStart(2, '0')}T${String(h).padStart(2, '0')}:00:00`;
const oneBand = (label = 'A', minimum = 1, capacity = 2) => [{ label, minimum, capacity, sessions: [{ start: day(10, 10), end: day(10, 11) }] }];
let seq = 0;
const phone = () => `010-7${String(seq++ % 1000).padStart(3, '0')}-${String(Math.floor(Math.random() * 9000) + 1000)}`;

async function headerState(page) {
  return page.evaluate(() => ({
    logout: [...document.querySelectorAll('header button')].some(b => b.textContent.trim() === '로그아웃'),
    login: [...document.querySelectorAll('header a')].some(a => a.textContent.trim() === '로그인'),
    hostLink: [...document.querySelectorAll('header a')].some(a => a.textContent.trim() === '강사 공간'),
  }));
}

export default [
  {
    id: 'A01', group: 'AUTH', name: '회원가입 → 로그인 → 로그아웃 (실제 화면, 세션, CSRF)', files: ACCOUNT,
    async run(t) {
      const user = await t.actor('user', '신규 회원');
      const email = t.email('user');
      await t.step('회원가입 화면에서 이름·전화·이메일·비밀번호 입력 후 가입', { expect: '201 가입 완료 안내', actor: user }, async () => {
        const r = await signupUI(t, user, { name: 'E2E 신규', phone: phone(), email, password: t.password });
        t.api('POST /auth/signup', r?.status(), 201);
        t.ui('가입 완료 안내', await user.page.getByRole('status').first().textContent(), '가입했습니다', 'includes');
        const row = await t.db.userByEmail(email);
        t.dbCheck('users 행 생성, role=USER', [row?.email, row?.role], [email, 'USER']);
        t.dbCheck('비밀번호는 bcrypt 해시로 저장(평문 아님)', /^\$2[aby]\$12\$/.test(row?.password_hash ?? '') && row.password_hash !== t.password, true);
      });
      await t.step('로그인 화면에서 같은 이메일·비밀번호로 로그인', { expect: '204 + 헤더에 로그아웃 버튼', actor: user }, async () => {
        const r = await loginUI(t, user, email);
        t.api('POST /auth/login', r.status(), 204);
        const me = await t.get(user, '/me');
        t.api('GET /me (세션 쿠키)', [me.status, me.body?.email, me.body?.role], [200, email, 'USER']);
        t.ui('헤더 로그아웃 버튼 표시', (await headerState(user.page)).logout, true);
      });
      await t.step('틀린 비밀번호로 로그인 시도(새 창)', { expect: '401 + 오류 문구', kind: 'error' }, async () => {
        const other = await t.actor('wrong', '틀린 비밀번호');
        const r = await loginUI(t, other, email, t.password + 'x');
        t.api('틀린 비밀번호 로그인', r.status(), 401);
        t.ui('로그인 오류 문구', await other.page.locator('form [role=alert]').textContent(), '로그인 정보가 올바른지 확인해 주세요.');
      });
      await t.step('로그아웃 클릭', { expect: '204 + 세션 종료', actor: user }, async () => {
        const r = await logoutUI(user);
        t.api('POST /auth/logout', r.status(), 204);
        await user.page.getByRole('link', { name: '로그인' }).waitFor();
        t.ui('헤더에 로그인 링크 복귀', (await headerState(user.page)).login, true);
        t.api('로그아웃 후 GET /me', (await t.get(user, '/me')).status, 401);
      });
    },
  },
  {
    id: 'A02', group: 'AUTH', name: '중복 이메일 가입 409 (대소문자만 다른 이메일 포함)', files: ACCOUNT,
    async run(t) {
      const first = await t.step('첫 번째 계정 가입·로그인', { expect: '가입 성공' }, () => account(t, 'owner', '기존 회원'));
      const dup = await t.actor('dup', '중복 가입 시도');
      await t.step('같은 이메일을 대문자로 바꿔 화면에서 가입', { expect: '409 + 화면 오류', kind: 'error', actor: dup }, async () => {
        const r = await signupUI(t, dup, { name: '중복', phone: phone(), email: first.email.toUpperCase(), password: t.password });
        t.api('중복 가입 응답', r?.status(), 409);
        t.ui('화면 오류 문구', await dup.page.locator('form [role=alert]').textContent(), '현재 상태에서는 처리할 수 없습니다', 'includes');
        t.dbCheck('같은 이메일 users 행 1개', Number(await t.db.value('SELECT COUNT(*) FROM users WHERE email=?', [first.email])), 1);
      });
    },
  },
  {
    id: 'A03', group: 'AUTH', name: '빈 값·형식 오류 입력: 화면 검증 + API 400', files: ACCOUNT,
    async run(t) {
      const guest = await t.actor('guest', '입력 오류');
      await t.step('이메일 형식이 아닌 값·7자 비밀번호로 가입 버튼 클릭', { expect: '브라우저 검증으로 요청 자체가 안 나감', kind: 'error', actor: guest }, async () => {
        const r = await signupUI(t, guest, { name: '형식오류', phone: phone(), email: 'not-an-email', password: 'short7!' });
        t.ui('요청 미발생(화면 검증에서 차단)', r, null);
        const validity = await guest.page.evaluate(() => [...document.querySelectorAll('form input')].map(i => [i.name, i.validity.valid]));
        t.ui('이메일·비밀번호 입력칸 invalid', validity.filter(([, ok]) => !ok).map(([n]) => n).sort(), ['email', 'password']);
      });
      const cases = [
        ['이름 공백', { name: '   ', phone: phone(), password: t.password }],
        ['전화번호 형식 오류', { name: '오류', phone: 'abc-phone', password: t.password }],
        ['비밀번호 7자', { name: '오류', phone: phone(), password: 'Ab1!xyz' }],
        ['비밀번호 72바이트 초과(한글 25자=75바이트)', { name: '오류', phone: phone(), password: '가'.repeat(25) }],
        ['이메일 형식 오류', { name: '오류', phone: phone(), password: t.password, email: 'no-at-sign.e2e.test' }],
      ];
      for (const [i, [label, body]] of cases.entries()) {
        await t.step(`API 직접 호출: ${label}`, { expect: '400', kind: 'error', actor: guest }, async () => {
          const email = body.email ?? t.email('bad' + i);
          const r = await t.post(guest, '/auth/signup', { ...body, email });
          t.api(`${label} → 400`, r.status, 400);
          t.dbCheck(`${label} → users 행 없음`, Number(await t.db.value('SELECT COUNT(*) FROM users WHERE email=?', [email.toLowerCase()])), 0);
        });
      }
    },
  },
  {
    id: 'A04', group: 'AUTH', name: '가입 요청에 role:"HOST"/"ADMIN" 끼워 넣기 → 항상 USER', files: ACCOUNT,
    async run(t) {
      for (const role of ['HOST', 'ADMIN']) {
        const actor = await t.actor(role.toLowerCase(), `${role} 주입`);
        const email = t.email(role.toLowerCase());
        await t.step(`signup 본문에 role:"${role}" 추가`, { expect: '201이지만 권한은 USER', kind: 'error', actor }, async () => {
          const r = await t.post(actor, '/auth/signup', { email, password: t.password, name: role + ' 주입', phone: phone(), role });
          t.api('가입 응답', r.status, 201);
          t.dbCheck('users.role', (await t.db.userByEmail(email))?.role, 'USER');
          await loginUI(t, actor, email);
          t.api('GET /me role', (await t.get(actor, '/me')).body?.role, 'USER');
          const page = await open(t, actor, '/profile');
          t.ui('내 정보 화면 역할', await page.locator('main').textContent(), '수강생', 'includes');
          t.ui('헤더에 강사 공간 없음', (await headerState(page)).hostLink, false);
        });
      }
    },
  },
  {
    id: 'A05', group: 'AUTH', name: '일반 회원(USER)의 강사 화면·API 접근 차단 403', files: [...COURSE, 'frontend/src/main.tsx (router)'],
    async run(t) {
      await t.setClock(day(1, 9));
      const user = await t.step('일반 회원 가입·로그인', { expect: 'USER' }, () => account(t, 'user', '일반 회원'));
      const title = `[A05] 권한 없는 등록 ${t.runner.runId}`;
      await t.step('주소창에 #/host/new 직접 입력', { expect: '등록 화면 대신 안내 링크', kind: 'error', actor: user }, async () => {
        const page = await open(t, user, '/host/new');
        t.ui('등록 폼 미노출', await page.getByRole('heading', { name: CREATE_HEADING }).count(), 0);
        t.ui('강사 등록 안내', await page.locator('main').textContent(), '강사 등록은 내 정보에서 할 수 있습니다.', 'includes');
        t.ui('헤더 강사 공간 링크 없음', (await headerState(page)).hostLink, false);
      });
      await t.step('강사 API 직접 호출(목록·일정 점검·등록)', { expect: '모두 403', kind: 'error', actor: user }, async () => {
        t.api('GET /host/courses', (await t.get(user, '/host/courses')).status, 403);
        const draft = { title, description: 'x', category: 'DIY', region: '서울', address: '비공개', price: 1000, closesAt: day(1, 10),
          maxOpen: 1, method: 'POINTS', candidates: oneBand().map(c => ({ ...c, sessions: c.sessions.map(s => ({ startsAt: s.start, endsAt: s.end })) })) };
        t.api('POST /host/ranked-courses/schedule-check', (await t.post(user, '/host/ranked-courses/schedule-check', draft)).status, 403);
        const r = await t.post(user, '/host/ranked-courses', draft);
        t.api('POST /host/ranked-courses', [r.status, r.body?.message], [403, '이 기능을 사용할 권한이 없습니다.']);
        t.dbCheck('courses 행 생성 안 됨', Number(await t.db.value('SELECT COUNT(*) FROM courses WHERE title=?', [title])), 0);
      });
    },
  },
  {
    id: 'A06', group: 'AUTH', name: '다른 강사의 클래스: 관리 화면 404, 판정 실행 거부', files: [...COURSE, 'backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (decide)'],
    async run(t) {
      await t.isolateQueue();
      await t.setClock(day(1, 9));
      const owner = await t.step('강사 A 준비', { expect: '강사' }, () => account(t, 'hosta', '강사 A', { host: true }));
      const other = await t.step('강사 B 준비', { expect: '강사' }, () => account(t, 'hostb', '강사 B', { host: true }));
      const course = await t.step('강사 A가 클래스 등록', { expect: '201', actor: owner }, () =>
        createCourse(t, owner, { title: `[A06] 강사 A 클래스`, closesAt: day(1, 10), candidates: oneBand() }));
      await t.step('강사 B가 #/host/courses/{id} 직접 접근', { expect: '404 안내', kind: 'error', actor: other }, async () => {
        const page = await open(t, other, `/host/courses/${course}`);
        await page.getByRole('alert').first().waitFor();
        t.ui('화면 오류 문구', await page.getByRole('alert').first().textContent(), '요청한 클래스를 찾을 수 없습니다.');
        t.api('GET /host/courses/{id} (강사 B)', (await t.get(other, `/host/courses/${course}`)).status, 404);
        const mine = await t.get(owner, `/host/courses/${course}`);
        t.api('GET /host/courses/{id} (강사 A, 소유자)', [mine.status, mine.body?.addressDetail], [200, 'E2E 상세주소 7층']);
      });
      await t.step('마감 후 강사 B가 판정 API 호출', { expect: '400 본인 클래스만', kind: 'error', actor: other }, async () => {
        await t.setClock(day(1, 10));
        const r = await t.post(other, `/host/courses/${course}/ranked/decide`);
        t.api('decide (강사 B)', [r.status, r.body?.message], [400, '본인 클래스만 판정할 수 있습니다.']);
        const db = await t.db.course(course);
        t.dbCheck('판정 안 됨: phase RECRUITING, decided_at NULL', [db.phase, db.decided_at], ['RECRUITING', null]);
      });
    },
  },
  {
    id: 'A07', group: 'AUTH', name: '강사가 자기 클래스에 수강 신청 차단', files: ['backend/src/main/java/kr/moimyeon/api/PaymentFlow.java (start)', 'frontend/src/ranked.tsx'],
    async run(t) {
      await t.isolateQueue();
      await t.setClock(day(1, 9));
      const host = await t.step('강사 준비', { expect: '강사' }, () => account(t, 'host', '강사', { host: true }));
      const course = await t.step('클래스 등록', { expect: '201', actor: host }, () =>
        createCourse(t, host, { title: '[A07] 자기 신청 차단', closesAt: day(1, 10), candidates: oneBand() }));
      await t.step('강사가 수강생용 상세 화면을 열고, API로 결제 신청 시도', { expect: '신청 버튼 없음 + 400', kind: 'error', actor: host }, async () => {
        const ui = await readPanel(await openCourse(t, host, course));
        t.ui('신청 버튼 미노출', ui.payButton, false);
        const view = (await t.get(host, `/courses/${course}/ranked`)).body;
        const r = await t.post(host, `/courses/${course}/ranked/checkout`, { idempotencyKey: crypto.randomUUID(), scenario: 'APPROVE',
          request: { slotIds: [view.candidates[0].candidate.id], autoConfirmSlotIds: [], allowMove: true, receiveProposals: true, mockPrepay: true } });
        t.api('본인 클래스 결제 신청', [r.status, r.body?.message], [400, '본인 클래스에 신청할 수 없습니다.']);
        t.dbCheck('강사 결제 기록 없음', (await t.db.student(course, host.email)).checkouts.length, 0);
      });
    },
  },
  {
    id: 'A08', group: 'AUTH', name: '상세 주소: 확정 반 등록+유효 결제 수강생과 강사에게만 공개', files: ['backend/src/main/java/kr/moimyeon/api/CourseController.java (detail visible_address)', 'frontend/src/main.tsx (CourseDetail)'],
    async run(t) {
      await t.isolateQueue();
      await t.setClock(day(1, 9));
      const host = await t.step('강사 준비', { expect: '강사' }, () => account(t, 'host', '강사', { host: true }));
      const s1 = await t.step('수강생 준비', { expect: 'USER' }, () => account(t, 's1', '수강생'));
      const outsider = await t.step('미신청 회원 준비', { expect: 'USER' }, () => account(t, 'out', '미신청 회원'));
      const guest = await t.actor('guest', '비로그인 방문자');
      const course = await t.step('클래스 등록(상세 주소 포함)', { expect: '201', actor: host }, () =>
        createCourse(t, host, { title: '[A08] 주소 공개 범위', closesAt: day(1, 10), candidates: oneBand(), address: 'E2E 상세주소 7층' }));
      const visible = async (label, actor, expected) => {
        const ui = await readPanel(await openCourse(t, actor, course));
        const api = await t.get(actor, `/courses/${course}`);
        t.ui(`${label} 화면 상세 주소`, ui.address, expected ? 'E2E 상세주소 7층' : null);
        t.api(`${label} API addressDetail`, api.body?.addressDetail ?? null, expected ? 'E2E 상세주소 7층' : null);
      };
      await t.step('수강생 결제 신청(승인) 후 판정 전', { expect: '모두 비공개(강사 제외)', actor: s1 }, async () => {
        await openCourse(t, s1, course);
        await applyUI(s1.page, { choices: ['A'], auto: ['A'] });
        await t.pump(1);
        await visible('수강생(판정 전)', s1, false);
        await visible('강사', host, true);
        const st = await t.db.student(course, s1.email);
        t.dbCheck('수강생 결제 HELD(아직 배정 전)', st.app?.payment_state, 'HELD');
      });
      await t.step('마감·판정 → 개설 확정', { expect: '등록 수강생에게만 공개' }, async () => {
        await t.setClock(day(1, 10), { sweep: true });
        await visible('등록 수강생', s1, true);
        await visible('미신청 회원', outsider, false);
        await visible('비로그인 방문자', guest, false);
        const db = await t.db.course(course);
        const st = await t.db.student(course, s1.email);
        t.dbCheck('공개 조건(courses CONFIRMED, REGISTERED, ALLOCATED, 반 CONFIRMED)',
          [db.course_status, st.app?.state, st.app?.payment_state, db.slots[0].status], ['CONFIRMED', 'REGISTERED', 'ALLOCATED', 'CONFIRMED']);
      });
      await t.step('수강생이 취소 → 환불', { expect: '다시 비공개', actor: s1 }, async () => {
        await openCourse(t, s1, course);
        // cancelUI starts waiting for the response before it clicks, so a fast 204 is never missed.
        t.api('취소 응답', await cancelUI(s1.page), 204);
        await t.pump(2);
        await visible('취소한 수강생', s1, false);
        t.dbCheck('결제 REFUNDED', (await t.db.student(course, s1.email)).app?.payment_state, 'REFUNDED');
      });
    },
  },
  {
    id: 'A09', group: 'AUTH', name: 'CSRF 토큰 없는 변경 요청 403 (세션은 유지)', files: ['backend/src/main/java/kr/moimyeon/api/SecurityConfig.java', 'frontend/src/api.ts'],
    async run(t) {
      const user = await t.step('회원 가입·로그인', { expect: 'USER' }, () => account(t, 'user', '회원'));
      const email = t.email('nocsrf');
      await t.step('CSRF 헤더 없이 가입·로그아웃·호스트 등록 POST', { expect: '모두 403', kind: 'error', actor: user }, async () => {
        const req = user.context.request, base = t.config.frontendUrl + '/api';
        const signup = await req.post(base + '/auth/signup', { data: { email, password: t.password, name: 'x', phone: phone() } });
        const logout = await req.post(base + '/auth/logout');
        const host = await req.post(base + '/me/host-profile', { data: { bio: 'csrf 없이' } });
        t.api('signup / logout / host-profile', [signup.status(), logout.status(), host.status()], [403, 403, 403]);
        t.dbCheck('가입 행 없음', Number(await t.db.value('SELECT COUNT(*) FROM users WHERE email=?', [email])), 0);
        t.dbCheck('역할 변경 없음', (await t.db.userByEmail(user.email)).role, 'USER');
        const page = await open(t, user, '/');
        t.ui('세션 유지(로그아웃 버튼)', (await headerState(page)).logout, true);
        t.api('GET /me 여전히 200', (await t.get(user, '/me')).status, 200);
      });
    },
  },
];
