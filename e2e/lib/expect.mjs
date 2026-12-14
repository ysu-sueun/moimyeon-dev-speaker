// One expectation checked three times: what the student's screen shows, what the API returns to that
// student, and what MySQL holds. Keys match the W01-W12 JSON "expect" step so those files are reused as-is.
import { COURSE_STATUS, REASONS, STATES, openCourse, readPanel } from './ui.mjs';

const word = state => state === 'NONE' || state == null ? null : (STATES[state] ?? state);

export async function expectStudent(t, actor, courseId, exp) {
  const who = actor.label;
  // ---- API (as that student, same session cookie) ----
  const view = (await t.get(actor, `/courses/${courseId}/ranked`)).body;
  const checkouts = (await t.get(actor, `/courses/${courseId}/ranked/checkouts`)).body ?? [];
  const labelOf = id => view.candidates.find(c => c.candidate.id === id)?.candidate.label ?? null;
  const cand = label => view.candidates.find(c => c.candidate.label === (label ?? view.candidates[0].candidate.label));
  // ---- DB ----
  const course = await t.db.course(courseId);
  const student = await t.db.student(courseId, actor.email);
  const dbSlot = label => course.slots.find(s => s.label === (label ?? course.slots[0].label));
  // ---- UI (fresh load of the class page in the student's own window) ----
  await t.focus(actor);
  const page = await openCourse(t, actor, courseId);
  const ui = await readPanel(page);
  const uiCand = label => ui.candidates.find(c => c.label === (label ?? ui.candidates[0]?.label));

  if ('phase' in exp) {
    t.api(`${who} 모집 단계`, view.state, exp.phase);
    t.dbCheck(`ranked_recruitments.phase`, course.phase, exp.phase);
    const phaseText = { CANCELLED: '모집이 무산되었습니다', PROPOSING: '잠정 선택된 반에서 추가 수락을 받고 있습니다' }[exp.phase];
    if (phaseText) t.ui(`${who} 화면 단계 안내`, ui.sectionText, phaseText, 'includes');
    else t.ui(`${who} 화면 클래스 상태`, ui.headline, COURSE_STATUS[exp.phase] ?? exp.phase);
  }
  if ('application' in exp) {
    t.api(`${who} 신청 상태`, view.application?.state ?? 'NONE', exp.application);
    t.dbCheck(`${who} ranked_applications.state`, student.app?.state ?? 'NONE', exp.application);
    t.ui(`${who} 화면 신청 상태`, ui.application, word(exp.application));
  }
  if ('slot' in exp) {
    t.api(`${who} 배정 반`, labelOf(view.application?.slot) ?? 'NONE', exp.slot);
    t.dbCheck(`${who} assigned_slot_id`, student.app?.slot_label ?? 'NONE', exp.slot);
    t.ui(`${who} 화면 배정 반`, ui.slot, exp.slot === 'NONE' ? null : exp.slot);
  }
  if ('payment' in exp) {
    t.api(`${who} 결제 상태`, view.paymentState, exp.payment);
    t.dbCheck(`${who} ranked_payments.state`, student.app?.payment_state ?? null, exp.payment);
    t.ui(`${who} 화면 결제 상태`, ui.payment, word(exp.payment));
  }
  if ('checkout' in exp) {
    t.api(`${who} PG 결제 기록`, checkouts[0]?.state ?? null, exp.checkout);
    t.dbCheck(`${who} gateway_checkouts.state`, student.checkouts[0]?.state ?? null, exp.checkout);
    t.ui(`${who} 화면 PG 상태`, ui.checkout, word(exp.checkout));
  }
  if ('offers' in exp) {
    t.api(`${who} 받은 제안 수`, view.offers?.length ?? 0, exp.offers);
    t.dbCheck(`${who} ranked_offers PENDING 수`, student.pendingOffers.length, exp.offers);
    t.ui(`${who} 화면 제안 카드 수`, ui.offers, exp.offers);
  }
  if ('reason' in exp) {
    t.api(`${exp.candidate ?? '첫 후보'} 미개설 사유`, cand(exp.candidate)?.decisionReason ?? null, exp.reason);
    t.dbCheck(`ranked_decision_notes.reason (${exp.candidate ?? '첫 후보'})`, dbSlot(exp.candidate)?.reason ?? null, exp.reason);
    t.ui(`화면 미개설 사유 (${exp.candidate ?? '첫 후보'})`, uiCand(exp.candidate)?.text, REASONS[exp.reason] ?? exp.reason, 'includes');
  }
  if ('opened' in exp) {
    const want = [...exp.opened].sort();
    t.api('개설 확정 반', view.candidates.filter(c => c.state === 'CONFIRMED').map(c => c.candidate.label).sort(), want);
    t.dbCheck('course_slots CONFIRMED', course.slots.filter(s => s.status === 'CONFIRMED').map(s => s.label).sort(), want);
    t.ui('화면 개설 표시 반', ui.candidates.filter(c => c.text.includes('개설 · 자리 배정')).map(c => c.label).sort(), want);
  }
  if ('refillClosed' in exp) {
    t.api('충원 종료 여부', cand(exp.candidate)?.refillClosed ?? null, exp.refillClosed);
    const first = await t.db.value(`SELECT MIN(r.starts_at) FROM ranked_sessions r JOIN course_slots s ON s.id=r.slot_id
      WHERE s.course_id=? AND s.id=?`, [courseId, dbSlot(exp.candidate).id]);
    const cutoff = new Date(new Date(first.slice(0, 10) + 'T18:00:00+09:00').getTime() - 86400000);
    const now = new Date(t.runner.clockState.now.slice(0, 19) + '+09:00');
    t.dbCheck('첫 회차 전날 18:00 경과(ranked_sessions 기준)', now >= cutoff, exp.refillClosed);
    t.ui('화면 충원 종료 표시', uiCand(exp.candidate)?.text, '충원 종료', exp.refillClosed ? 'includes' : 'notIncludes');
  }
  const inv = await t.db.invariants(courseId);
  t.dbCheck('불변식: 정원(제안 대기 포함) 초과 없음', inv.overCapacity, 0);
  t.dbCheck('불변식: 배정자는 ALLOCATED 결제 보유', inv.unfunded, 0);
  return { view, checkouts, course, student, ui };
}
