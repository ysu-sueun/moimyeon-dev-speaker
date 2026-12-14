// Test data built through the real HTTP API (signup, login, host profile, class registration).
// The visible "first time" flows (signup form, host form, class form) are exercised by their own scenarios.
import { loginUI } from './ui.mjs';

let phoneSeq = 0;
const phone = () => '010-' + String(1000 + (phoneSeq++ % 9000)).padStart(4, '0') + '-' + String(Math.floor(Math.random() * 9000) + 1000);

/** Opens a window for a new account, signs it up via API and logs in through the login screen. */
export async function account(t, key, label, { host = false, name } = {}) {
  const actor = await t.actor(key, label);
  const email = t.email(key);
  const signup = await t.http(actor, 'POST', '/auth/signup', { email, password: t.password, name: name ?? label, phone: phone() });
  if (signup.status !== 201) throw new Error(`${label} 가입 실패 HTTP ${signup.status} ${JSON.stringify(signup.body)}`);
  const login = await loginUI(t, actor, email);
  if (login.status() !== 204) throw new Error(`${label} 로그인 실패 HTTP ${login.status()}`);
  if (host) {
    const profile = await t.http(actor, 'POST', '/me/host-profile', { bio: `${label} 소개 (E2E)` });
    if (profile.status !== 200) throw new Error(`${label} 강사 등록 실패 HTTP ${profile.status}`);
  }
  actor.email = email;
  return actor;
}

/** Registers a class as the host through POST /api/host/ranked-courses (the same call the form makes). */
export async function createCourse(t, host, { title, price = 50000, closesAt, maxOpen = 1, method = 'POINTS', category = 'DIY',
  region = '서울 성동구', address = 'E2E 상세주소 7층', description = 'E2E 시나리오 클래스', candidates }) {
  const draft = { title, description, category, region, address, price, closesAt, maxOpen, method,
    candidates: candidates.map(c => ({ label: c.label, minimum: c.minimum, capacity: c.capacity,
      sessions: c.sessions.map(s => ({ startsAt: s.start ?? s.startsAt, endsAt: s.end ?? s.endsAt })) })) };
  const result = await t.http(host, 'POST', '/host/ranked-courses', draft);
  if (result.status !== 201) throw new Error(`클래스 등록 실패 HTTP ${result.status} ${JSON.stringify(result.body)}`);
  return t.trackCourse(result.body.id);
}

/** Slot ids by label from the public ranked view. */
export async function slotIds(t, actor, courseId) {
  const view = await t.get(actor, `/courses/${courseId}/ranked`);
  return Object.fromEntries(view.body.candidates.map(c => [c.candidate.label, c.candidate.id]));
}
