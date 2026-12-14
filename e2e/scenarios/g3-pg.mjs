// Group 3: the real Node mock PG. Every scenario is chosen on the student's screen, the worker is pumped
// through the control API, and the PG ledger file (attempt counters) proves there is no double charge/refund.
import { account, createCourse, slotIds } from '../lib/fixtures.mjs';
import { expectStudent } from '../lib/expect.mjs';
import { applyUI, cancelUI, openCourse, readPanel } from '../lib/ui.mjs';

const FILES = ['backend/src/main/java/kr/moimyeon/api/PaymentFlow.java', 'backend/src/main/java/kr/moimyeon/api/MockGatewayClient.java',
  'mock-pg/server.mjs', 'frontend/src/ranked.tsx (checkout)'];
const day = (d, h, m = 0, s = 0) => `2030-01-${String(d).padStart(2, '0')}T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;

async function setup(t, title, studentCount = 1) {
  await t.isolateQueue();
  await t.setClock(day(1, 9));
  const host = await t.step('강사 준비', { expect: '강사' }, () => account(t, 'host', '강사', { host: true }));
  const students = [];
  for (let i = 1; i <= studentCount; i++) students.push(await t.step(`수강생${i} 준비`, { expect: 'USER' }, () => account(t, 's' + i, '수강생' + i)));
  const course = await t.step('클래스 등록(A: 최소 1·정원 2, 5만원)', { expect: '201', actor: host }, () =>
    createCourse(t, host, { title: `[${t.id}] ${title}`, closesAt: day(1, 10),
      candidates: [{ label: 'A', minimum: 1, capacity: 2, sessions: [{ start: day(10, 10), end: day(10, 11) }] }] }));
  return { host, s: students[0], students, course };
}
async function pay(t, actor, course, scenario) {
  return t.step(`${actor.label} 화면에서 PG 시나리오 "${scenario}" 선택 후 결제`, { expect: '202 요청 생성(PENDING)', actor }, async () => {
    await openCourse(t, actor, course);
    const r = await applyUI(actor.page, { choices: ['A'], auto: ['A'], scenario });
    t.api('POST /ranked/checkout', [r.status, r.body?.state], [202, 'PENDING']);
    const rows = (await t.db.student(course, actor.email)).checkouts;
    t.dbCheck('gateway_checkouts 생성', rows.find(c => c.id === r.body?.id)?.state, 'PENDING');
    await t.advance({ seconds: 1 }); // a real person never pays twice in the same instant
    return r.body;
  });
}
const latest = async (t, course, actor) => (await t.db.student(course, actor.email)).checkouts[0];
async function ledgerIs(t, course, actor, exp, label = 'PG 장부') {
  const id = (await latest(t, course, actor)).id;
  const entry = t.ledger()[id] ?? {};
  const pick = Object.fromEntries(Object.keys(exp).map(k => [k, entry[k] ?? null]));
  t.dbCheck(`${label} (${Object.keys(exp).join('·')})`, pick, exp);
}

export default [
  {
    id: 'P01', group: 'PG', name: 'APPROVE: 승인 → 신청 저장(선결제 보관)', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 정상 승인');
      await pay(t, s, course, 'APPROVE');
      await t.step('화면 PG 상태 확인(워커 실행 전)', { expect: '요청 생성', actor: s }, async () =>
        t.ui('화면 PG 상태', (await readPanel(await openCourse(t, s, course))).checkout, '요청 생성'));
      await t.step('결제 워커 1회', { expect: 'APPLIED' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'APPLIED', payment: 'HELD', application: 'SUBMITTED' });
      await t.verify('PG 장부', () => ledgerIs(t, course, s, { amount: 50000, state: 'PAID', chargeAttempts: 1, refundAttempts: 0 }));
    },
  },
  {
    id: 'P02', group: 'PG', name: 'DECLINE: 거절 → 신청 없음 → 새 요청 ID로 재결제 승인', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 거절 후 재시도');
      const first = await pay(t, s, course, 'DECLINE');
      await t.step('결제 워커 1회', { expect: 'DECLINED' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'DECLINED', application: 'NONE' });
      const second = await pay(t, s, course, 'APPROVE');
      await t.step('결제 워커 1회', { expect: 'APPLIED' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'APPLIED', payment: 'HELD' });
      await t.verify('요청 ID와 장부', async () => {
        t.api('재시도는 새 요청 ID', first.id !== second.id, true);
        const rows = (await t.db.student(course, s.email)).checkouts;
        t.dbCheck('결제 기록 2건(최신 APPLIED, 이전 DECLINED)', rows.map(r => r.state), ['APPLIED', 'DECLINED']);
        const ledger = t.ledger();
        t.dbCheck('장부: 거절 건 1회 시도, 승인 건 1회 시도', [ledger[first.id]?.state, ledger[first.id]?.chargeAttempts, ledger[second.id]?.state, ledger[second.id]?.chargeAttempts],
          ['DECLINED', 1, 'PAID', 1]);
      });
    },
  },
  {
    id: 'P03', group: 'PG', name: 'SERVER_ERROR: 503 두 번 → 백오프 재시도 → 승인', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 서버 오류');
      await pay(t, s, course, 'SERVER_ERROR');
      // Each worker run is its own step, so in --step mode every state (PENDING → UNKNOWN 1 → UNKNOWN 2 → APPLIED)
      // can be seen in MySQL while the run is paused before the next step.
      const failure = async (n, wait) => {
        await expectStudent(t, s, course, { checkout: 'UNKNOWN', application: 'NONE' });
        await t.verify(`실패 ${n}회 기록`, async () => {
          const c = await latest(t, course, s);
          t.dbCheck('attempts·last_error', [c.attempts, c.last_error], [n, 'IllegalStateException']);
          const now = t.runner.clockState.now.slice(0, 19).replace('T', ' ');
          t.dbCheck(`다음 재시도까지 ${wait}초(백오프)`, Number(await t.db.value(
            'SELECT TIMESTAMPDIFF(SECOND, ?, next_attempt_at) FROM gateway_checkouts WHERE id=?', [now, c.id])), wait);
          t.ui('화면 실패 횟수', (await readPanel(await openCourse(t, s, course))).sectionText, `실패 횟수 ${n}`, 'includes');
          await ledgerIs(t, course, s, { state: null, chargeAttempts: n });
        });
      };
      await t.step('결제 워커 1회 → PG 503 (첫 번째 실패)', { expect: 'UNKNOWN, 실패 1회, 5초 뒤 재시도', kind: 'error' }, async () => {
        t.api('pump processed', (await t.pump(1)).processed, 1);
      });
      await failure(1, 5);
      await t.step('같은 시각에 워커 재실행', { expect: '백오프(5초) 전이라 처리 없음' }, async () => {
        t.api('pump processed', (await t.pump(1)).processed, 0);
      });
      await t.step('20초 전진 + 결제 워커 1회 → PG 503 (두 번째 실패)', { expect: 'UNKNOWN, 실패 2회, 10초 뒤 재시도', kind: 'error' }, async () => {
        await t.advance({ seconds: 20 });
        t.api('pump processed', (await t.pump(1)).processed, 1);
      });
      await failure(2, 10);
      await t.step('20초 전진 + 결제 워커 1회 → PG 승인 (세 번째 시도)', { expect: 'APPLIED, 실패 횟수 0으로 초기화' }, async () => {
        await t.advance({ seconds: 20 });
        t.api('pump processed', (await t.pump(1)).processed, 1);
      });
      await expectStudent(t, s, course, { checkout: 'APPLIED', payment: 'HELD', application: 'SUBMITTED' });
      await t.verify('성공 후 기록', async () => t.dbCheck('attempts 초기화', (await latest(t, course, s)).attempts, 0));
      await t.verify('PG 장부', () => ledgerIs(t, course, s, { state: 'PAID', chargeAttempts: 3 }));
    },
  },
  {
    id: 'P04', group: 'PG', name: 'TIMEOUT_BEFORE_APPROVAL: 승인 전 응답 지연 두 번 → 승인', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 승인 전 지연');
      await pay(t, s, course, 'TIMEOUT_BEFORE_APPROVAL');
      await t.step('결제 워커 1회(2초 타임아웃)', { expect: 'UNKNOWN', kind: 'error' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'UNKNOWN', application: 'NONE' });
      await t.verify('지연 중 장부: 아직 승인 없음', () => ledgerIs(t, course, s, { state: null, chargeAttempts: 1 }));
      await t.step('20초씩 전진하며 워커 4회', { expect: '두 번째 지연 후 세 번째 승인' }, () => t.pump(4, 20));
      await expectStudent(t, s, course, { checkout: 'APPLIED', payment: 'HELD' });
      await t.verify('PG 장부', () => ledgerIs(t, course, s, { state: 'PAID', chargeAttempts: 3 }));
    },
  },
  {
    id: 'P05', group: 'PG', name: 'TIMEOUT_AFTER_APPROVAL: 승인 후 응답 유실 → 조회로 복구, 이중 청구 없음', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 승인 후 유실');
      await pay(t, s, course, 'TIMEOUT_AFTER_APPROVAL');
      await t.step('결제 워커 1회(PG는 승인했지만 응답 유실)', { expect: 'UNKNOWN', kind: 'error' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'UNKNOWN', application: 'NONE' });
      await t.verify('PG 쪽은 이미 승인', () => ledgerIs(t, course, s, { state: 'PAID', chargeAttempts: 1 }));
      await t.step('6초 뒤 워커 1회', { expect: '거래 조회(GET)로 승인 확인 → APPLIED' }, async () => { await t.setClock(day(1, 9, 0, 6)); await t.pump(1); });
      await expectStudent(t, s, course, { checkout: 'APPLIED', payment: 'HELD' });
      await t.verify('이중 청구 없음', () => ledgerIs(t, course, s, { state: 'PAID', chargeAttempts: 1 }));
    },
  },
  {
    id: 'P06', group: 'PG', name: 'REFUND_ERROR: 취소 환불 503 두 번 → 재시도 → 환불 1건', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 환불 오류');
      await pay(t, s, course, 'REFUND_ERROR');
      await t.step('결제 워커 1회', { expect: 'APPLIED' }, () => t.pump(1));
      await t.step('수강생이 화면에서 취소', { expect: '204 + 환불 요청', actor: s }, async () => {
        await openCourse(t, s, course);
        t.api('취소', await cancelUI(s.page), 204);
      });
      await t.step('환불 워커 1회(503)', { expect: 'REFUND_PENDING 유지', kind: 'error' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'REFUND_PENDING', payment: 'REFUND_PENDING', application: 'CANCELLED' });
      await t.step('20초씩 전진하며 워커 4회', { expect: 'REFUNDED' }, () => t.pump(4, 20));
      await expectStudent(t, s, course, { checkout: 'REFUNDED', payment: 'REFUNDED' });
      await t.verify('PG 장부', () => ledgerIs(t, course, s, { state: 'REFUNDED', chargeAttempts: 1, refundAttempts: 3 }));
    },
  },
  {
    id: 'P07', group: 'PG', name: 'REFUND_TIMEOUT: 환불 완료 후 응답 유실 → 조회로 복구, 이중 환불 없음', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, 'PG 환불 유실');
      await pay(t, s, course, 'REFUND_TIMEOUT');
      await t.step('결제 워커 1회', { expect: 'APPLIED' }, () => t.pump(1));
      await t.step('수강생이 화면에서 취소', { expect: '204', actor: s }, async () => {
        await openCourse(t, s, course);
        t.api('취소', await cancelUI(s.page), 204);
      });
      await t.step('환불 워커 1회(PG는 환불했지만 응답 유실)', { expect: 'REFUND_PENDING', kind: 'error' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'REFUND_PENDING' });
      await t.verify('PG 쪽은 이미 환불', () => ledgerIs(t, course, s, { state: 'REFUNDED', refundAttempts: 1 }));
      await t.step('6초 뒤 워커 1회', { expect: '조회로 환불 확인 → REFUNDED' }, async () => { await t.advance({ seconds: 6 }); await t.pump(1); });
      await expectStudent(t, s, course, { checkout: 'REFUNDED', payment: 'REFUNDED', application: 'CANCELLED' });
      await t.verify('이중 환불 없음', () => ledgerIs(t, course, s, { state: 'REFUNDED', refundAttempts: 1, chargeAttempts: 1 }));
    },
  },
  {
    id: 'P08', group: 'PG', name: '같은 요청 ID: 동일 내용 재전송은 같은 결과, 내용 변경·타인 사용은 409', files: FILES,
    async run(t) {
      const { s, students, course } = await setup(t, '요청 ID 재사용', 2);
      const other = students[1];
      const ids = await slotIds(t, s, course);
      const key = crypto.randomUUID();
      const body = scenario => ({ idempotencyKey: key, scenario,
        request: { slotIds: [ids.A], autoConfirmSlotIds: [ids.A], allowMove: true, receiveProposals: true, mockPrepay: true } });
      await t.step('같은 요청 ID로 같은 내용 두 번 전송', { expect: '둘 다 202, 같은 결제 1건', actor: s }, async () => {
        const a = await t.post(s, `/courses/${course}/ranked/checkout`, body('APPROVE'));
        const b = await t.post(s, `/courses/${course}/ranked/checkout`, body('APPROVE'));
        t.api('1·2회차 응답', [a.status, b.status, a.body?.id === b.body?.id], [202, 202, true]);
      });
      await t.step('같은 요청 ID로 시나리오만 DECLINE으로 변경', { expect: '409', kind: 'error', actor: s }, async () => {
        const r = await t.post(s, `/courses/${course}/ranked/checkout`, body('DECLINE'));
        t.api('내용 변경', [r.status, r.body?.message], [409, '같은 요청 ID의 내용을 바꿀 수 없습니다.']);
      });
      await t.step('다른 수강생이 같은 요청 ID 사용', { expect: '409', kind: 'error', actor: other }, async () => {
        const r = await t.post(other, `/courses/${course}/ranked/checkout`, body('APPROVE'));
        t.api('타인 사용', [r.status, r.body?.message], [409, '다른 결제 요청과 중복된 ID입니다.']);
        t.dbCheck('다른 수강생 결제 기록 없음', (await t.db.student(course, other.email)).checkouts.length, 0);
      });
      await t.step('UUID가 아닌 요청 ID', { expect: '400', kind: 'error', actor: s }, async () => {
        const r = await t.post(s, `/courses/${course}/ranked/checkout`, { ...body('APPROVE'), idempotencyKey: 'not-a-uuid' });
        t.api('잘못된 요청 ID', [r.status, r.body?.message], [400, '유효한 결제 요청 ID가 필요합니다.']);
      });
      await t.verify('결제 기록', async () => {
        const rows = await t.db.rows('SELECT id,scenario,state FROM gateway_checkouts WHERE id=?', [key]);
        t.dbCheck('요청 ID 행 1개, 시나리오 APPROVE 유지', rows.map(r => [r.scenario, r.state]), [['APPROVE', 'PENDING']]);
        t.dbCheck('수강생 결제 기록 1건', (await t.db.student(course, s.email)).checkouts.length, 1);
        t.ui('수강생 화면 PG 상태', (await readPanel(await openCourse(t, s, course))).checkout, '요청 생성');
      });
    },
  },
  {
    id: 'P09', group: 'PG', name: '결제 진행 중 중복 결제 차단(화면 버튼 비활성 + API 409)', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, '진행 중 중복 결제');
      await pay(t, s, course, 'APPROVE');
      await t.step('워커 실행 전 다시 결제 시도', { expect: '화면 버튼 비활성, API 409', kind: 'error', actor: s }, async () => {
        await openCourse(t, s, course);
        const r = await applyUI(s.page, { choices: ['A'], auto: ['A'] });
        t.ui('결제 버튼 비활성', r.status, 'BUTTON_DISABLED');
        const ids = await slotIds(t, s, course);
        const api = await t.post(s, `/courses/${course}/ranked/checkout`, { idempotencyKey: crypto.randomUUID(), scenario: 'APPROVE',
          request: { slotIds: [ids.A], autoConfirmSlotIds: [ids.A], allowMove: true, receiveProposals: true, mockPrepay: true } });
        t.api('새 요청 ID로 중복 결제', [api.status, api.body?.message], [409, '진행 중인 결제·환불을 먼저 확인해 주세요.']);
        t.dbCheck('결제 기록 1건', (await t.db.student(course, s.email)).checkouts.length, 1);
      });
      await t.step('결제 워커 1회', { expect: 'APPLIED, 청구 1회' }, () => t.pump(1));
      await t.verify('장부', () => ledgerIs(t, course, s, { chargeAttempts: 1, state: 'PAID' }));
    },
  },
  {
    id: 'P10', group: 'PG', name: '신규 모집에 구형 /ranked/apply·/ranked/pay 직접 호출 차단', files: ['backend/src/main/java/kr/moimyeon/api/RankedController.java', ...FILES],
    async run(t) {
      const { s, course } = await setup(t, '구형 API 차단');
      const ids = await slotIds(t, s, course);
      await t.step('POST /ranked/apply, /ranked/pay 직접 호출', { expect: '409 / 400', kind: 'error', actor: s }, async () => {
        const apply = await t.post(s, `/courses/${course}/ranked/apply`, { slotIds: [ids.A], autoConfirmSlotIds: [ids.A], allowMove: true, receiveProposals: true, mockPrepay: true });
        t.api('apply', [apply.status, apply.body?.message], [409, '신규 신청은 모의 PG 결제 화면을 사용하세요.']);
        const payR = await t.post(s, `/courses/${course}/ranked/pay`, { success: true });
        t.api('pay', [payR.status, payR.body?.message], [400, '새 모집은 신청 시 모의 선결제를 사용합니다.']);
        const st = await t.db.student(course, s.email);
        t.dbCheck('신청·결제 기록 없음', [st.app, st.checkouts.length], [null, 0]);
        const ui = await readPanel(await openCourse(t, s, course));
        t.ui('화면은 PG 결제 버튼만 제공, 신청 없음', [ui.payButton, ui.application], [true, null]);
      });
    },
  },
  {
    id: 'P11', group: 'PG', name: '마감 후 승인된 결제 → 자동 보상 환불 (W11)', files: FILES,
    async run(t) {
      const { s, course } = await setup(t, '마감 후 승인 보상');
      await pay(t, s, course, 'APPROVE');
      await t.step('워커가 돌기 전에 마감 시각 도달 + 스케줄러', { expect: '신청 없이 판정 → 무산' }, () => t.setClock(day(1, 10), { sweep: true }));
      await t.step('결제 워커 1회', { expect: '승인됐지만 접수 불가 → REFUND_PENDING' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'REFUND_PENDING', application: 'NONE' });
      await t.verify('보상 사유', async () => t.dbCheck('last_error', (await latest(t, course, s)).last_error, 'APPLICATION_REJECTED'));
      await t.step('결제 워커 1회', { expect: 'REFUNDED' }, () => t.pump(1));
      await expectStudent(t, s, course, { checkout: 'REFUNDED' });
      await t.verify('PG 장부', () => ledgerIs(t, course, s, { state: 'REFUNDED', chargeAttempts: 1, refundAttempts: 1 }));
    },
  },
];
