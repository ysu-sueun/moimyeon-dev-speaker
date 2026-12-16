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
      feeType: 'NEGOTIABLE', feeAmount: null, contactPhone: phone(), contactEmail: email, jobTitle: 'E2E 강사' });   // 결정 021 G: 직업·활동 필수
    if (profile.status !== 200) throw new Error(`${label} 강사 등록 실패 HTTP ${profile.status} ${JSON.stringify(profile.body)}`);
  }
  actor.email = email;
  return actor;
}

/**
 * 8a: 섭외 시나리오용 강사. 가입·로그인(화면) 뒤 강사 프로필·요일별 가능 시간·외부 일정을 실제 API로 넣는다.
 * 화면으로 등록하는 흐름 자체는 B01이 따로 확인한다.
 */
export async function bookingInstructor(t, key, label, { fields = ['PRIVACY'], sido = 'ULSAN', sigungu,
  rules = [{ weekday: 1, start: '09:00', end: '18:00' }], blocks = [] } = {}) {
  const actor = await account(t, key, label);
  const contactPhone = phone();
  const profile = await t.http(actor, 'PUT', '/me/instructor-profile', { intro: `${label} 소개 (E2E)`, fields, mainTopics: `${label} 강의 주제`,
    careerSummary: 'E2E 경력', baseSido: sido, baseSigungu: sigungu, regions: [{ sido, sigungu }], feeType: 'NEGOTIABLE', feeAmount: null,
    contactPhone, contactEmail: actor.email, jobTitle: 'E2E 강사' });
  if (profile.status !== 200) throw new Error(`${label} 강사 등록 실패 HTTP ${profile.status} ${JSON.stringify(profile.body)}`);
  const saved = await t.http(actor, 'PUT', '/me/availability', { rules });
  if (saved.status !== 200) throw new Error(`${label} 가능 시간 저장 실패 HTTP ${saved.status} ${JSON.stringify(saved.body)}`);
  for (const b of blocks) {
    const r = await t.http(actor, 'POST', '/me/schedule-blocks', { kind: 'EXTERNAL_LECTURE', memo: null, ...b });
    if (r.status !== 201) throw new Error(`${label} 외부 일정 실패 HTTP ${r.status} ${JSON.stringify(r.body)}`);
  }
  actor.id = (await t.get(actor, '/me')).body.id;
  actor.contactPhone = contactPhone;
  return actor;
}

/** 8a: 섭외 요청 본문. slots = [[startsAt, endsAt], …] (한국 시각, 분 단위). */
export function requestBody(instructorId, org, slots, { sido = 'ULSAN', sigungu = '중구' } = {}) {
  return { instructorId, orgName: org, contactName: '박담당', contactPhone: '010-3333-4444', topic: `${org} 법정 의무교육`,
    requestNote: null, audience: '전 직원', expectedHeadcount: 40, sido, sigungu, addressDetail: 'E2E로 1', budget: 300000,
    slots: slots.map(([startsAt, endsAt]) => ({ startsAt, endsAt })) };
}
