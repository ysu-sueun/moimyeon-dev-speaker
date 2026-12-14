// Group 4: time-injected recruitment, decision, offers, refill, moves and cancellations.
// W01-W12 are read from backend/workflow-scenarios/*.json (the same files the JUnit harness uses) and replayed
// through real browsers: checkout/cancel/respond/settings are clicks, time/pump/sweep use the control API.
import fs from 'node:fs';
import path from 'node:path';
import { ROOT_DIR } from '../lib/config.mjs';
import { account, createCourse, slotIds } from '../lib/fixtures.mjs';
import { expectStudent } from '../lib/expect.mjs';
import { STATES, applyUI, cancelUI, openCourse, readPanel, respondUI, settingsUI } from '../lib/ui.mjs';

const FILES = ['backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java', 'backend/src/main/java/kr/moimyeon/api/RankedAllocator.java',
  'backend/src/main/java/kr/moimyeon/api/PaymentFlow.java', 'frontend/src/ranked.tsx'];
const TITLES = {
  W01: '확정 후 취소 → 환불 + 상위 지망 자동 이동 + 추가 모집',
  W02: '미동의 후보 1시간 제안 수락 → 최소 인원 충족·개설 확정',
  W03: '제안 응답 만료 → 잠정 반 무산·전원 환불',
  W04: '결제 거절과 승인 후 응답 유실 복구',
  W05: '강사 일정 충돌로 미개설 (HOST_CONFLICT)',
  W06: '판정 지연으로 제안 시간 부족 (OFFER_WINDOW_ELAPSED)',
  W07: '출발 반 최소 인원 보호 → 신규 결제자 충원 후 상위 이동',
  W08: '정규반 2회차 겹침으로 동시 개설 차단 (NOT_SELECTED)',
  W09: '과거 시각 주입에서도 제안 수락 흐름 동일',
  W10: '환불 오류 재시도 → REFUNDED',
  W11: '마감 후 승인된 결제 자동 보상 환불',
  W12: '명시적 거절 → 후보 철회·잠정 반 무산·환불',
};

function describe(step) {
  const who = step.user ? `수강생${step.user}` : '';
  switch (step.op) {
    case 'checkout': return [`${who}이 [${step.choices.join(', ')}] 지망, 자동확정 [${(step.auto ?? []).join(', ')}], PG ${step.scenario ?? 'APPROVE'}로 결제 신청`, '결제 요청 접수(202)'];
    case 'pump': return [`결제·환불 워커 ${step.rounds ?? 1}회 실행${step.advanceSeconds ? ` (회당 ${step.advanceSeconds}초 전진)` : ''}`, 'PG 처리 진행'];
    case 'time': return [`서버 가상 시각을 ${step.at.replace('T', ' ')}로 이동${step.sweep === false ? '' : ' + 스케줄러 1회'}`, '판정·만료·충원 처리'];
    case 'cancel': return [`${who}이 신청·등록 취소`, '취소 처리(204)'];
    case 'respond': return [`${who}이 제안 ${step.accept ? '수락' : '거절'}`, step.accept ? '수락 처리' : '거절 처리'];
    case 'settings': return [`${who}이 자동 확정/이동 설정 변경`, '설정 저장'];
    case 'decide': return ['강사가 마감 배정 실행', '판정'];
    case 'sweep': return ['스케줄러 1회 실행', '판정·만료·충원'];
    case 'snapshot': return ['현재 상태 기록(스크린샷·DB)', '-'];
    case 'expect': return [`${who} 결과 확인: ${Object.entries(step).filter(([k]) => !['op', 'user'].includes(k)).map(([k, v]) => `${k}=${JSON.stringify(v)}`).join(', ')}`, '화면·API·DB 일치'];
    default: return [step.op, '-'];
  }
}

function workflow(file, method) {
  const spec = JSON.parse(fs.readFileSync(file, 'utf8'));
  const code = spec.name.slice(0, 3);
  const effective = method === 'FILE' ? (spec.method ?? 'POINTS') : method;
  return {
    id: method === 'FILE' ? code : `${code}-${effective.slice(0, 3)}`,
    group: 'WORKFLOW',
    name: `${TITLES[code] ?? spec.name} [${effective}]`,
    files: [`backend/workflow-scenarios/${path.basename(file)}`, ...FILES],
    async run(t) {
      await t.isolateQueue();
      await t.setClock(spec.now);
      const users = [...new Set(spec.steps.filter(s => s.user).map(s => s.user))].sort((a, b) => a - b);
      const host = await t.step('강사 계정 준비(가입·로그인·강사 등록)', { expect: '강사 창 열림' }, () => account(t, 'host', '강사', { host: true }));
      const students = {};
      for (const u of users) students[u] = await t.step(`수강생${u} 계정 준비`, { expect: '수강생 창 열림' },
        () => account(t, `s${u}`, `수강생${u}`));

      const candidates = spec.candidates;
      if (spec.seedConflict) {
        await t.step('같은 강사의 겹치는 기존 클래스를 먼저 개설 확정시킴(실제 신청·결제·판정)', { expect: '기존 클래스 CONFIRMED', actor: host }, async () => {
          const blocker = await createCourse(t, host, { title: `[${t.id}] 기존 확정 수업`, price: spec.price, closesAt: spec.closesAt,
            maxOpen: spec.maxOpen, method: effective, candidates });
          const seed = await account(t, 's90', '기존 수업 수강생');
          await openCourse(t, seed, blocker);
          await applyUI(seed.page, { choices: [candidates[0].label], auto: [candidates[0].label] });
          await t.pump(1);
          t.blocker = blocker;
        });
      }
      const course = await t.step('강사가 클래스 등록(POST /api/host/ranked-courses, 실제 세션+CSRF)', { expect: '등록 201', actor: host },
        () => createCourse(t, host, { title: `[${t.id}] ${TITLES[code] ?? spec.name}`, price: spec.price, closesAt: spec.closesAt,
          maxOpen: spec.maxOpen, method: effective, candidates }));
      const ids = await slotIds(t, host, course);
      await t.verify('등록 결과', async () => {
        const page = await openCourse(t, host, course, { host: true });
        const ui = await readPanel(page);
        t.ui('강사 화면 후보 목록', ui.candidates.map(c => c.label), candidates.map(c => c.label));
        t.api('후보 slot id 발급', Object.keys(ids), candidates.map(c => c.label));
        const db = await t.db.course(course);
        t.dbCheck('flow_version=2, phase=RECRUITING', [db.flow_version, db.phase], [2, 'RECRUITING']);
      });

      for (const [i, step] of spec.steps.entries()) {
        const actor = step.user ? students[step.user] : host;
        const [text, expect] = describe(step);
        await t.step(`#${i + 1} ${text}`, { expect, actor }, async () => {
          switch (step.op) {
            case 'checkout': {
              await openCourse(t, actor, course);
              const r = await applyUI(actor.page, { choices: step.choices, auto: step.auto ?? [], allowMove: step.allowMove ?? true,
                receive: true, scenario: step.scenario ?? 'APPROVE' });
              t.api(`${actor.label} 결제 요청 응답`, r.status, 202);
              const ui = await readPanel(actor.page);
              t.ui(`${actor.label} 화면 PG 상태 표시`, ui.checkout, '', 'truthy');
              break;
            }
            case 'pump': await t.pump(step.rounds ?? 1, step.advanceSeconds ?? 0); break;
            case 'time': await t.setClock(step.at, { sweep: step.sweep !== false }); break;
            case 'sweep': await t.sweep(); break;
            case 'decide': {
              const r = await t.post(host, `/host/courses/${course}/ranked/decide`);
              t.api('마감 배정 실행 응답', r.status, 204);
              break;
            }
            case 'cancel': {
              await openCourse(t, actor, course);
              t.api(`${actor.label} 취소 응답`, await cancelUI(actor.page), 204);
              break;
            }
            case 'respond': {
              await openCourse(t, actor, course);
              t.api(`${actor.label} 제안 응답`, await respondUI(actor.page, step.accept), 204);
              break;
            }
            case 'settings': {
              await openCourse(t, actor, course);
              t.api(`${actor.label} 설정 저장`, await settingsUI(actor.page, { auto: step.auto ?? [], allowMove: step.allowMove ?? true, receive: true }), 204);
              break;
            }
            case 'snapshot': {
              await actor.page.screenshot({ path: path.join(t.runner.resultDir, `${t.id}-snapshot-${i + 1}.png`) }).catch(() => {});
              break;
            }
            case 'expect': {
              const { op, user, ...exp } = step;
              await expectStudent(t, actor, course, exp);
              break;
            }
            default: throw new Error('알 수 없는 op: ' + step.op);
          }
        });
      }
    },
  };
}

// ---------- additional group-4 scenarios not covered by W01-W12 ----------
const day = (d, h, m = 0) => `2030-01-${String(d).padStart(2, '0')}T${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:00`;
const one = (label, minimum, capacity, d, h) => ({ label, minimum, capacity, sessions: [{ start: day(d, h), end: day(d, h + 1) }] });

async function setup(t, title, { candidates, maxOpen = 1, price = 50000, students = [] }) {
  await t.isolateQueue();
  await t.setClock(day(1, 9));
  const host = await t.step('강사 계정 준비', { expect: '강사 창 열림' }, () => account(t, 'host', '강사', { host: true }));
  const people = {};
  for (const [i, s] of students.entries()) people[s] = await t.step(`${s} 계정 준비`, { expect: '수강생 창 열림' }, () => account(t, 'u' + (i + 1), s));
  const course = await t.step('클래스 등록(API)', { expect: '등록 201', actor: host }, () =>
    createCourse(t, host, { title: `[${t.id}] ${title}`, price, closesAt: day(1, 10), maxOpen, candidates }));
  return { host, people, course };
}
async function pay(t, actor, course, choices, auto, extra = {}) {
  await t.step(`${actor.label}이 [${choices.join(', ')}] 지망, 자동확정 [${auto.join(', ')}]로 결제 신청`, { expect: '결제 요청 202', actor }, async () => {
    await openCourse(t, actor, course);
    const r = await applyUI(actor.page, { choices, auto, ...extra });
    t.api(`${actor.label} 결제 요청`, r.status, 202);
    await t.advance({ seconds: 1 }); // distinct request times, as with real clicks
  });
}

const extras = [
  {
    id: 'F01', group: 'WORKFLOW', name: '마감 전 신청 수정: 유지 후보 접수순 보존, 삭제 후 재추가는 새 순번',
    files: ['backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (submit)', 'backend/src/main/java/kr/moimyeon/api/PaymentFlow.java (start)'],
    async run(t) {
      const { people: p, course } = await setup(t, '신청 수정', { candidates: [one('A', 1, 3, 10, 10), one('B', 1, 3, 10, 14)], maxOpen: 2, students: ['수강생1', '수강생2'] });
      const s1 = p['수강생1'], s2 = p['수강생2'];
      await pay(t, s1, course, ['A', 'B'], ['A', 'B']);
      await pay(t, s2, course, ['A'], ['A']);
      await t.step('결제 워커 실행', { expect: '두 신청 APPLIED' }, () => t.pump(2));
      const before = await t.db.student(course, s1.email);
      const s2Pref = (await t.db.student(course, s2.email)).preferences[0];
      await t.step('수강생1이 B를 빼고 [A]만 남겨 수정(재결제 없이 수정)', { expect: '기존 선결제로 수정, 추가 청구 없음', actor: s1 }, async () => {
        await openCourse(t, s1, course);
        const r = await applyUI(s1.page, { choices: ['A'], auto: ['A'] });
        t.api('수정 요청 응답(기존 결제 기록 반환)', [r.status, r.body?.state], [202, 'APPLIED']);
        t.ui('수정 안내 문구', (await readPanel(s1.page)).alert, '기존 선결제로 신청을 수정했습니다', 'includes');
      });
      await t.step('수강생1이 다시 [A, B]로 수정(B 재추가)', { expect: 'B는 새 접수 번호', actor: s1 }, async () => {
        await openCourse(t, s1, course);
        await applyUI(s1.page, { choices: ['A', 'B'], auto: ['A', 'B'] });
      });
      await t.verify('접수 순번과 청구 횟수', async () => {
        const after = await t.db.student(course, s1.email);
        const id = (list, label) => list.find(x => x.label === label)?.id;
        t.dbCheck('유지한 A의 접수 번호(preferences.id) 보존', id(after.preferences, 'A'), id(before.preferences, 'A'));
        t.dbCheck('재추가한 B는 수강생2 접수보다 뒤 번호', id(after.preferences, 'B') > s2Pref.id, true);
        t.dbCheck('수강생1 결제 기록 1건(추가 청구 없음)', after.checkouts.length, 1);
        const entry = t.ledger()[after.checkouts[0].id];
        t.dbCheck('PG 장부 승인 시도 1회', entry?.chargeAttempts, 1);
        const view = (await t.get(s1, `/courses/${course}/ranked`)).body;
        t.api('API 지망 순서', view.preferences.map(id2 => view.candidates.find(c => c.candidate.id === id2).candidate.label), ['A', 'B']);
        const ui = await readPanel(await openCourse(t, s1, course));
        t.ui('화면 신청 상태', ui.application, STATES.SUBMITTED);
      });
    },
  },
  {
    id: 'F02', group: 'WORKFLOW', name: '확약 기반 복수 반 개설 + 잔여 한도 잠정 개설(PROPOSING/AWAITING_HOST)',
    files: ['backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (decide)', 'frontend/src/ranked.tsx'],
    async run(t) {
      const { host, people: p, course } = await setup(t, '확약+잠정 개설', {
        candidates: [one('A', 1, 2, 10, 10), one('B', 1, 2, 10, 14), one('C', 2, 2, 10, 18)], maxOpen: 3,
        students: ['수강생1', '수강생2', '수강생3', '수강생4'] });
      await pay(t, p['수강생1'], course, ['A'], ['A']);
      await pay(t, p['수강생2'], course, ['B'], ['B']);
      await pay(t, p['수강생3'], course, ['C'], ['C']);
      await pay(t, p['수강생4'], course, ['C'], []);
      await t.step('결제 워커 실행', { expect: '4건 APPLIED' }, () => t.pump(4));
      await t.step('모집 마감 시각으로 이동 + 스케줄러', { expect: 'A·B 확정, C 잠정 개설' }, () => t.setClock(day(1, 10), { sweep: true }));
      await expectStudent(t, p['수강생1'], course, { phase: 'PROPOSING', application: 'REGISTERED', slot: 'A', payment: 'ALLOCATED' });
      await expectStudent(t, p['수강생2'], course, { application: 'REGISTERED', slot: 'B' });
      await expectStudent(t, p['수강생3'], course, { application: 'CONDITIONAL', slot: 'C' });
      await expectStudent(t, p['수강생4'], course, { application: 'OFFER_PENDING', offers: 1 });
      await t.verify('반 상태(강사 화면 포함)', async () => {
        const db = await t.db.course(course);
        t.dbCheck('A·B CONFIRMED, C AWAITING_HOST', db.slots.map(s => s.status), ['CONFIRMED', 'CONFIRMED', 'AWAITING_HOST']);
        const view = (await t.get(host, `/courses/${course}/ranked`)).body;
        t.api('API 반 상태', view.candidates.map(c => c.state), ['CONFIRMED', 'CONFIRMED', 'AWAITING_HOST']);
        const ui = await readPanel(await openCourse(t, host, course, { host: true }));
        t.ui('C 잠정 개설 표시', ui.candidates.find(c => c.label === 'C')?.text, '잠정 개설 · 추가 수락 확인 중', 'includes');
        t.ui('C 수락 대기 자리 표시', ui.candidates.find(c => c.label === 'C')?.text, '수락 대기 자리 1명', 'includes');
      });
    },
  },
  {
    id: 'F03', group: 'WORKFLOW', name: '정확히 1시간 만료 시각에 수락 → 만료·철회·다음 대기자 제안, 타인 제안 ID 차단',
    files: ['backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (respond, advance, fill)', 'frontend/src/ranked.tsx'],
    async run(t) {
      const { people: p, course } = await setup(t, '만료 경계', { candidates: [one('A', 2, 2, 10, 10)],
        students: ['수강생1', '수강생2', '수강생3'] });
      await pay(t, p['수강생1'], course, ['A'], ['A']);
      await pay(t, p['수강생2'], course, ['A'], []);
      await pay(t, p['수강생3'], course, ['A'], []);
      await t.step('결제 워커 실행', { expect: '3건 APPLIED' }, () => t.pump(3));
      await t.step('마감(10:00) + 스케줄러', { expect: 'A 잠정 개설, 수강생2에게 제안(11:00 만료)' }, () => t.setClock(day(1, 10), { sweep: true }));
      await expectStudent(t, p['수강생2'], course, { phase: 'PROPOSING', application: 'OFFER_PENDING', offers: 1 });
      const offer = (await t.db.student(course, p['수강생2'].email)).pendingOffers[0];
      await t.verify('제안 만료 시각', async () => t.dbCheck('ranked_offers.expires_at', offer?.expires_at?.slice(0, 19), '2030-01-01 11:00:00'));
      await t.step('타인(수강생3)이 수강생2의 제안 ID로 수락 시도', { expect: '409 이미 응답했거나 종료된 제안', kind: 'error', actor: p['수강생3'] }, async () => {
        const r = await t.post(p['수강생3'], `/courses/${course}/ranked/respond`, { offerId: offer.id, accept: true });
        t.api('타인 제안 수락 거부', [r.status, r.body?.message], [409, '이미 응답했거나 종료된 제안입니다.']);
        const s2 = await t.db.student(course, p['수강생2'].email);
        t.dbCheck('수강생2 제안은 그대로 PENDING', s2.pendingOffers.length, 1);
      });
      await t.step('가상 시각을 정확히 11:00:00으로(스케줄러 없이) 맞추고 수강생2가 화면에서 수락 클릭', { expect: '만료 처리(EXPIRED)', kind: 'error', actor: p['수강생2'] }, async () => {
        await openCourse(t, p['수강생2'], course);
        await t.setClock(day(1, 11));
        t.api('수락 요청 응답', await respondUI(p['수강생2'].page, true), 204);
      });
      await t.verify('만료·철회·다음 대기자', async () => {
        const s2 = await t.db.student(course, p['수강생2'].email);
        t.dbCheck('수강생2 제안 EXPIRED', s2.offers.map(o => o.state), ['EXPIRED']);
        t.dbCheck('수강생2 A 지망 철회(withdrawn)', !!s2.preferences.find(x => x.label === 'A')?.withdrawn, true);
        const ui = await readPanel(await openCourse(t, p['수강생2'], course));
        t.ui('수강생2 화면 철회 안내', ui.candidates[0]?.text, '거절 또는 만료로 철회한 후보입니다.', 'includes');
        const view = (await t.get(p['수강생2'], `/courses/${course}/ranked`)).body;
        t.api('수강생2 API withdrawnSlotIds', view.withdrawnSlotIds.length, 1);
      });
      await expectStudent(t, p['수강생3'], course, { application: 'OFFER_PENDING', offers: 1 });
      await t.step('수강생3이 수락', { expect: 'A 최소 인원 충족 → 개설 확정', actor: p['수강생3'] }, async () => {
        await openCourse(t, p['수강생3'], course);
        t.api('수강생3 수락', await respondUI(p['수강생3'].page, true), 204);
      });
      await expectStudent(t, p['수강생1'], course, { phase: 'CONFIRMED', application: 'REGISTERED' });
      await expectStudent(t, p['수강생3'], course, { application: 'REGISTERED', slot: 'A' });
    },
  },
  {
    id: 'F04', group: 'WORKFLOW', name: '배정·제안 진행 중 신청서 재작성 차단 + 반복 취소 시 중복 환불 없음',
    files: ['backend/src/main/java/kr/moimyeon/api/PaymentFlow.java (start)', 'backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (cancel)'],
    async run(t) {
      const { people: p, course } = await setup(t, '재작성 차단', { candidates: [one('A', 2, 3, 10, 10)], students: ['수강생1', '수강생2'] });
      await pay(t, p['수강생1'], course, ['A'], ['A']);
      await pay(t, p['수강생2'], course, ['A'], []);
      await t.step('결제 워커 실행', { expect: '2건 APPLIED' }, () => t.pump(2));
      await t.step('마감 + 스케줄러', { expect: '수강생1 CONDITIONAL, 수강생2 제안 대기' }, () => t.setClock(day(1, 10), { sweep: true }));
      const ids = await slotIds(t, p['수강생2'], course);
      await t.step('제안 대기 중인 수강생2가 신청서 재작성(API) 시도', { expect: '409 배정·제안 중 수정 불가', kind: 'error', actor: p['수강생2'] }, async () => {
        const ui = await readPanel(await openCourse(t, p['수강생2'], course));
        t.ui('수강생2 화면에 결제/신청 버튼 없음', ui.payButton, false);
        const r = await t.post(p['수강생2'], `/courses/${course}/ranked/checkout`, { idempotencyKey: crypto.randomUUID(), scenario: 'APPROVE',
          request: { slotIds: [ids.A], autoConfirmSlotIds: [ids.A], allowMove: true, receiveProposals: true, mockPrepay: true } });
        t.api('재작성 거부(마감 후라 모집 기간 가드가 먼저 응답)', [r.status, r.body?.message], [409, '신청 가능한 모집 기간이 아닙니다.']);
        t.dbCheck('수강생2 결제 기록 1건 유지', (await t.db.student(course, p['수강생2'].email)).checkouts.length, 1);
      });
      await t.step('배정된 수강생1이 화면에서 취소', { expect: '취소 + 환불 요청', actor: p['수강생1'] }, async () => {
        await openCourse(t, p['수강생1'], course);
        t.api('취소 응답', await cancelUI(p['수강생1'].page), 204);
      });
      await t.step('같은 취소를 API로 한 번 더 요청', { expect: '204, 상태 변화 없음', actor: p['수강생1'] }, async () => {
        const r = await t.post(p['수강생1'], `/courses/${course}/ranked/cancel`);
        t.api('반복 취소 응답', r.status, 204);
      });
      await t.step('환불 워커 실행', { expect: 'REFUNDED' }, () => t.pump(3));
      await expectStudent(t, p['수강생1'], course, { application: 'CANCELLED', payment: 'REFUNDED', checkout: 'REFUNDED' });
      await t.verify('중복 환불 없음', async () => {
        const s1 = await t.db.student(course, p['수강생1'].email);
        t.dbCheck('결제 기록 1건', s1.checkouts.length, 1);
        t.dbCheck('PG 장부 환불 시도 1회', t.ledger()[s1.checkouts[0].id]?.refundAttempts, 1);
      });
    },
  },
  {
    id: 'F05', group: 'WORKFLOW', name: '빈자리 추천 노출 + 추가 모집 신청 + 첫 수업 전날 18:00 충원 종료',
    files: ['backend/src/main/java/kr/moimyeon/api/ConsentRecruitment.java (view, submit late)', 'frontend/src/ranked.tsx'],
    async run(t) {
      const { people: p, course } = await setup(t, '빈자리·충원 종료', { candidates: [one('A', 1, 3, 10, 10), one('B', 1, 3, 10, 14)],
        maxOpen: 2, students: ['수강생1', '수강생2', '추가수강생', '늦은수강생'] });
      await pay(t, p['수강생1'], course, ['A'], ['A'], { receive: true });
      await pay(t, p['수강생2'], course, ['B'], ['B'], { receive: false });
      await t.step('결제 워커 실행', { expect: '2건 APPLIED' }, () => t.pump(2));
      await t.step('마감 + 스케줄러', { expect: 'A·B 개설 확정' }, () => t.setClock(day(1, 10), { sweep: true }));
      await t.verify('빈자리 추천(제안 받기 동의자에게만)', async () => {
        const v1 = (await t.get(p['수강생1'], `/courses/${course}/ranked`)).body;
        const v2 = (await t.get(p['수강생2'], `/courses/${course}/ranked`)).body;
        const label = (v, id) => v.candidates.find(c => c.candidate.id === id)?.candidate.label;
        t.api('수강생1 추천 반', v1.recommendations.map(id => label(v1, id)), ['B']);
        t.api('수강생2 추천 없음(제안 받기 미동의)', v2.recommendations.length, 0);
        const ui = await readPanel(await openCourse(t, p['수강생1'], course));
        t.ui('수강생1 화면 빈자리 안내', ui.sectionText, '신청 가능한 빈자리', 'includes');
        const db = await t.db.course(course);
        t.dbCheck('B 정원 3 중 배정 1', db.slots.find(s => s.label === 'B').active_count, 1);
      });
      await t.step('A에 배정된 수강생1이 추가 모집 기간에 신청서 재작성(API) 시도', { expect: '409 배정·제안 중 수정 불가', kind: 'error', actor: p['수강생1'] }, async () => {
        const ids = await slotIds(t, p['수강생1'], course);
        const r = await t.post(p['수강생1'], `/courses/${course}/ranked/checkout`, { idempotencyKey: crypto.randomUUID(), scenario: 'APPROVE',
          request: { slotIds: [ids.B], autoConfirmSlotIds: [ids.B], allowMove: true, receiveProposals: true, mockPrepay: true } });
        t.api('배정자 재작성 거부', [r.status, r.body?.message], [409, '배정·제안 중에는 신청을 수정할 수 없습니다.']);
        const st = await t.db.student(course, p['수강생1'].email);
        t.dbCheck('수강생1 배정·결제 기록 유지', [st.app?.slot_label, st.checkouts.length], ['A', 1]);
      });
      await pay(t, p['추가수강생'], course, ['B'], ['B']);
      await t.step('결제 워커 실행', { expect: '추가 모집 신청 → B 등록' }, () => t.pump(2));
      await expectStudent(t, p['추가수강생'], course, { application: 'REGISTERED', slot: 'B', payment: 'ALLOCATED', checkout: 'APPLIED' });
      await t.step('첫 수업 전날 18:00(2030-01-09 18:00)으로 이동 + 스케줄러', { expect: '충원 종료' }, () => t.setClock(day(9, 18), { sweep: true }));
      await expectStudent(t, p['수강생1'], course, { refillClosed: true, candidate: 'A' });
      await t.step('늦은 수강생이 신청 시도', { expect: '화면에 신청 버튼 없음 + API 409', kind: 'error', actor: p['늦은수강생'] }, async () => {
        const ui = await readPanel(await openCourse(t, p['늦은수강생'], course));
        t.ui('신청 버튼 없음', ui.payButton, false);
        const ids = await slotIds(t, p['늦은수강생'], course);
        const r = await t.post(p['늦은수강생'], `/courses/${course}/ranked/checkout`, { idempotencyKey: crypto.randomUUID(), scenario: 'APPROVE',
          request: { slotIds: [ids.B], autoConfirmSlotIds: [ids.B], allowMove: true, receiveProposals: true, mockPrepay: true } });
        t.api('충원 종료 후 신청 거부', [r.status, r.body?.message], [409, '신청 가능한 모집 기간이 아닙니다.']);
        t.dbCheck('늦은 수강생 결제 기록 없음', (await t.db.student(course, p['늦은수강생'].email)).checkouts.length, 0);
      });
    },
  },
];

export default function (args) {
  const dir = path.join(ROOT_DIR, 'backend', 'workflow-scenarios');
  const methods = String(args.methods ?? 'FILE').toUpperCase().split(',');
  const files = fs.readdirSync(dir).filter(f => /^W\d+.*\.json$/.test(f)).sort();
  return [...methods.flatMap(m => files.map(f => workflow(path.join(dir, f), m))), ...extras];
}
