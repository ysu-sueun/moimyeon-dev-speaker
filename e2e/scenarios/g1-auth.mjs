// Group 1: accounts, sessions, roles and permissions, CSRF, and who may see the detailed address.
import { account } from '../lib/fixtures.mjs';
import { loginUI, logoutUI, open, signupUI } from '../lib/ui.mjs';

const ACCOUNT = ['backend/src/main/java/kr/moimyeon/api/AccountController.java', 'backend/src/main/java/kr/moimyeon/api/SecurityConfig.java', 'frontend/src/main.tsx (Login)'];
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
          // 7a: 역할 문구를 '수강생'에서 '섭외자'로 바꿨다(3b·4a 보고에서 예고). 검사 방식(포함 여부)은 그대로.
          t.ui('내 정보 화면 역할', await page.locator('main').textContent(), '섭외자', 'includes');
          t.ui('헤더에 강사 공간 없음', (await headerState(page)).hostLink, false);
        });
      }
    },
  },
  // 3b: A05~A08 (강사 클래스 화면·API 403, 다른 강사 클래스 404, 자기 클래스 신청 차단, 상세 주소 공개 범위)는
  //     지운 모집·결제 기능을 검증했다. 섭외 권한 시나리오는 5·6단계 API와 8단계 E2E에서 다시 만든다.
  {
    id: 'A09', group: 'AUTH', name: 'CSRF 토큰 없는 변경 요청 403 (세션은 유지)', files: ['backend/src/main/java/kr/moimyeon/api/SecurityConfig.java', 'frontend/src/api.ts'],
    async run(t) {
      const user = await t.step('회원 가입·로그인', { expect: 'USER' }, () => account(t, 'user', '회원'));
      const email = t.email('nocsrf');
      await t.step('CSRF 헤더 없이 가입·로그아웃 POST, 강사 프로필 PUT', { expect: '모두 403', kind: 'error', actor: user }, async () => {
        const req = user.context.request, base = t.config.frontendUrl + '/api';
        const signup = await req.post(base + '/auth/signup', { data: { email, password: t.password, name: 'x', phone: phone() } });
        const logout = await req.post(base + '/auth/logout');
        // 4단계: 옛 /me/host-profile 을 지워 같은 역할의 새 API(강사 프로필 저장)로 바꿨다. 기대값(403)은 그대로.
        const host = await req.put(base + '/me/instructor-profile', { data: { intro: 'csrf 없이' } });
        t.api('signup / logout / instructor-profile', [signup.status(), logout.status(), host.status()], [403, 403, 403]);
        t.dbCheck('가입 행 없음', Number(await t.db.value('SELECT COUNT(*) FROM users WHERE email=?', [email])), 0);
        t.dbCheck('역할 변경 없음', (await t.db.userByEmail(user.email)).role, 'USER');
        const page = await open(t, user, '/');
        t.ui('세션 유지(로그아웃 버튼)', (await headerState(page)).logout, true);
        t.api('GET /me 여전히 200', (await t.get(user, '/me')).status, 200);
      });
    },
  },
];
