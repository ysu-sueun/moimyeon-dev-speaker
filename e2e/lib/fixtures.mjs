// Test data built through the real HTTP API (signup, login, host profile).
// The visible "first time" flows (signup form, host form) are exercised by their own scenarios.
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
    // 4단계: 강사 등록 = 강사 프로필 저장 (PUT /api/me/instructor-profile)
    const profile = await t.http(actor, 'PUT', '/me/instructor-profile', { intro: `${label} 소개 (E2E)`, fields: ['LEADERSHIP'],
      mainTopics: 'E2E 강의', careerSummary: 'E2E 경력', baseSido: 'SEOUL', baseSigungu: '중구', regions: [{ sido: 'SEOUL' }],
      feeType: 'NEGOTIABLE', feeAmount: null, contactPhone: phone(), contactEmail: email });
    if (profile.status !== 200) throw new Error(`${label} 강사 등록 실패 HTTP ${profile.status} ${JSON.stringify(profile.body)}`);
  }
  actor.email = email;
  return actor;
}
