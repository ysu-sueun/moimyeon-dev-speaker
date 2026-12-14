// Page actions and readers. Selectors follow visible labels/roles (what a person sees), not CSS internals,
// so small markup changes do not break scenarios. The status words mirror frontend/src/ranked.tsx.
// dev-7: follows the redesigned screens (5-stage RankedCreate.tsx, 3-step booking panel, CoursePresentation.tsx).
export const STATES = {
  SUBMITTED: '접수 완료', WAITING: '예비 대기', UNPLACED: '미배정', PAYMENT_PENDING: '모의 결제 대기',
  REGISTERED: '등록 완료', CANCELLED: '취소', PAYMENT_FAILED: '결제 실패 또는 기한 만료',
  CONDITIONAL: '수락 완료 · 반 개설 대기', HELD: '선결제 보관 중', ALLOCATED: '배정에 연결된 선결제', OFFER_PENDING: '수락 응답 대기',
  PROPOSING: '추가 동의 확인 중', REFUND_PENDING: '환불 요청 · PG 확인 중', REFUND_REVIEW: '환불 재확인 필요',
  CHARGE_REVIEW: '결제 재확인 필요', UNKNOWN: '결제 결과 확인 중', APPLIED: '결제 및 신청 접수 완료', DECLINED: '결제 거절',
  PENDING: '요청 생성', PAID: '완료', FAILED: '실패', REFUNDED: '모의 환불 완료', VOID: '청구 취소',
};
// Status badge words on the class detail page (CoursePresentation.tsx). Compared exactly, not by substring.
export const COURSE_STATUS = { RECRUITING: '모집 중', CONFIRMED: '개설 확정', CANCELLED: '모집 종료', COMPLETED: '종료' };
export const REASONS = {
  HOST_CONFLICT: '강사의 기존 확정·잠정 수업과 일정이 겹쳐',
  OFFER_WINDOW_ELAPSED: '수강 제안에 필요한 시간이 남지 않아',
  INSUFFICIENT_APPLICANTS: '최소 인원에 미달',
  NOT_SELECTED: '다른 반 조합이 선택됐습니다',
  MINIMUM_NOT_MET: '제안 수락 인원을 확보하지 못했거나',
};
const PANEL = '내 일정에 맞춰 신청하기';
// The detail page shows this sentence in place of the address while it is still private.
const ADDRESS_HIDDEN = '상세 주소는 수강 확정 후 안내합니다.';
const esc = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

export async function open(t, actor, hash) {
  const page = actor.page;
  await page.goto(`${t.config.frontendUrl}/?v=${Date.now()}#${hash}`);
  await page.waitForLoadState('domcontentloaded');
  await page.locator('main').waitFor();
  return page;
}

// ---------- account ----------
export async function signupUI(t, actor, { name, phone, email, password }) {
  const page = await open(t, actor, '/login');
  await page.getByRole('button', { name: '회원가입' }).click();
  await page.getByLabel('이름').fill(name);
  await page.getByLabel('휴대전화').fill(phone);
  await page.getByLabel('이메일').fill(email);
  await page.getByLabel('비밀번호').fill(password);
  const response = page.waitForResponse(r => r.url().endsWith('/api/auth/signup'), { timeout: 8000 }).catch(() => null);
  await page.getByRole('button', { name: '가입하기' }).click();
  return response;
}
export async function loginUI(t, actor, email, password = t.password) {
  const page = await open(t, actor, '/login');
  await page.getByLabel('이메일').fill(email);
  await page.getByLabel('비밀번호').fill(password);
  const done = page.waitForResponse(r => r.url().endsWith('/api/auth/login'));
  await page.locator('form').getByRole('button', { name: '로그인' }).click();
  const response = await done;
  if (response.status() === 204) await page.getByRole('button', { name: '로그아웃' }).waitFor();
  actor.email = email;
  return response;
}
export async function logoutUI(actor) {
  const page = actor.page;
  const done = page.waitForResponse(r => r.url().endsWith('/api/auth/logout'));
  await page.getByRole('button', { name: '로그아웃' }).click();
  return done;
}
export async function becomeHostUI(t, actor, bio = 'E2E 테스트 강사입니다.') {
  const page = await open(t, actor, '/profile');
  await page.getByLabel('강사 소개').fill(bio);
  const done = page.waitForResponse(r => r.url().endsWith('/api/me/host-profile'));
  await page.getByRole('button', { name: '강사로 등록' }).click();
  await done;
  await page.getByText('강사 소개를 저장했습니다.').waitFor();
}

// ---------- class detail / apply panel ----------
export async function openCourse(t, actor, courseId, { host = false } = {}) {
  const page = await open(t, actor, `/${host ? 'host/' : ''}courses/${courseId}`);
  await page.getByRole('heading', { name: PANEL }).or(page.getByRole('alert')).first().waitFor();
  await page.waitForLoadState('networkidle').catch(() => {});
  return page;
}
const panel = page => page.locator('section').filter({ has: page.getByRole('heading', { name: PANEL }) }).last();
export const candidateItem = (page, label) => panel(page).locator('ul.cards > li')
  .filter({ has: page.locator('strong', { hasText: new RegExp('^' + esc(label) + '$') }) });

async function setChecked(locator, value) {
  if (!(await locator.count())) return false;
  if ((await locator.isChecked()) !== !!value) await locator.setChecked(!!value);
  return true;
}

/** Moves the booking panel to step n (1 일정 선택, 2 지망·동의, 3 결제 확인). Returns false if that step is locked. */
async function bookingStep(p, n) {
  const nav = p.getByRole('navigation', { name: '신청 단계' });
  if (!(await nav.count())) return true;
  const button = nav.getByRole('button', { name: new RegExp('^' + n + '\\. ') });
  if (!(await button.isEnabled())) return false;
  await button.click();
  return true;
}

/** Selects preferences in order and pays through the mock PG screen, step by step. Returns the checkout HTTP response. */
export async function applyUI(page, { choices, auto = [], allowMove = true, receive = true, prepay = true, scenario = 'APPROVE' }) {
  const p = panel(page);
  const button = p.getByRole('button', { name: '모의 PG 결제하고 신청' });
  await bookingStep(p, 1);
  for (let i = 0; i < 10; i++) {
    const clear = p.getByRole('button', { name: /지망 선택 해제/ }).first();
    if (!(await clear.count())) break;
    await clear.click();
  }
  for (const label of choices) await candidateItem(page, label).getByRole('button', { name: '지망 후보에 추가' }).click();
  if (!(await bookingStep(p, 2))) return { status: 'BUTTON_DISABLED', body: null };
  await setChecked(p.getByRole('checkbox', { name: /상위 지망으로 자동 이동/ }), allowMove);
  for (const label of choices) await setChecked(p.getByRole('checkbox', { name: `${label} 자동 수강 확정에 동의` }), auto.includes(label));
  await setChecked(p.getByRole('checkbox', { name: /빈자리 제안 받기/ }), receive);
  if (!(await bookingStep(p, 3))) return { status: 'BUTTON_DISABLED', body: null };
  await setChecked(p.getByRole('checkbox', { name: /모의 선결제에 동의/ }), prepay);
  const select = p.getByLabel('모의 PG 테스트 시나리오');
  if (await select.isEnabled()) await select.selectOption(scenario);
  if (!(await button.isEnabled())) return { status: 'BUTTON_DISABLED', body: null };
  const done = page.waitForResponse(r => /\/ranked\/checkout$/.test(r.url()) && r.request().method() === 'POST');
  await button.click();
  const response = await done;
  await page.waitForLoadState('networkidle').catch(() => {});
  // The PG status box renders after a follow-up GET; wait for it so screen reads never race the click.
  if (response.status() < 300) await p.locator('aside > strong').first().waitFor({ timeout: 5000 }).catch(() => {});
  return { status: response.status(), body: await response.json().catch(() => null) };
}
export async function cancelUI(page) {
  page.once('dialog', d => d.accept());
  const done = page.waitForResponse(r => /\/ranked\/cancel$/.test(r.url()));
  await panel(page).getByRole('button', { name: '신청·등록 취소' }).click();
  const response = await done;
  await page.waitForLoadState('networkidle').catch(() => {});
  return response.status();
}
export async function respondUI(page, accept) {
  const card = panel(page).locator('.offer-card').first();
  const done = page.waitForResponse(r => /\/ranked\/respond$/.test(r.url()));
  if (accept) await card.getByRole('button', { name: '수락' }).click();
  else { page.once('dialog', d => d.accept()); await card.getByRole('button', { name: '거절' }).click(); }
  const response = await done;
  await page.waitForLoadState('networkidle').catch(() => {});
  return response.status();
}
export async function settingsUI(page, { auto = [], allowMove = true, receive = true }) {
  const box = page.locator('fieldset').filter({ hasText: '자동 확정 및 제안 설정' });
  for (const cb of await box.getByRole('checkbox').all()) {
    const name = (await cb.evaluate(el => el.closest('label')?.textContent ?? '')).trim();
    if (name.endsWith('자동 확정 동의')) await setChecked(cb, auto.some(label => name.startsWith(label + ' ')));
    else if (name.includes('상위 지망 이동 허용')) await setChecked(cb, allowMove);
    else if (name.includes('빈자리 제안')) await setChecked(cb, receive);
  }
  const done = page.waitForResponse(r => /\/ranked\/settings$/.test(r.url()));
  await box.getByRole('button', { name: '설정 저장' }).click();
  return (await done).status();
}

/** Reads what the class detail screen currently shows (after a fresh load). */
export async function readPanel(page) {
  return page.evaluate(([PANEL_TITLE, HIDDEN]) => {
    const text = el => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
    const main = document.querySelector('main');
    const h1 = main?.querySelector('h1');
    const section = [...document.querySelectorAll('section')].find(s => text(s.querySelector('h2')) === PANEL_TITLE);
    const content = section?.querySelector(':scope > .booking-content') ?? section;
    const appP = content && [...content.children].find(c => c.tagName === 'DIV' && c.querySelector(':scope > p > strong'));
    const appStrong = appP?.querySelector(':scope > p > strong');
    const appLine = text(appStrong?.parentElement);
    const payment = section && [...section.querySelectorAll('p')].map(text).find(x => x.startsWith('모의 결제 · '));
    const checkout = text(section?.querySelector('aside > strong'));
    const candidates = section ? [...section.querySelectorAll('ul.cards > li')].map(li => ({
      label: text(li.querySelector(':scope > strong')), text: text(li),
      button: text(li.querySelector(':scope > button')) || null,
      buttonDisabled: li.querySelector(':scope > button')?.disabled ?? null })) : [];
    return {
      // headline = the course status badge; address = what the "수업 장소" section shows (null while hidden).
      title: text(h1), headline: text(main?.querySelectorAll('.detail-story .badges .badge')[1]) || null,
      address: (a => a && a !== HIDDEN ? a : null)(text(main?.querySelector('[id$="-location"] .detail-note'))),
      panel: !!section, application: text(appStrong) || null,
      slot: appStrong && appLine.startsWith(text(appStrong) + ' · ') ? appLine.slice(text(appStrong).length + 3) || null : null,
      payment: payment ? payment.slice('모의 결제 · '.length) : null,
      checkout: checkout ? checkout.replace(/^모의 PG · /, '') : null,
      offers: section ? section.querySelectorAll('.offer-card').length : 0,
      offerTitles: section ? [...section.querySelectorAll('.offer-card h3')].map(text) : [],
      candidates, sectionText: text(section), mainText: text(main),
      payButton: section ? [...section.querySelectorAll('button')].some(b => text(b) === '모의 PG 결제하고 신청') : false,
      alert: text(section?.querySelector('[role=alert]')) || null,
    };
  }, [PANEL, ADDRESS_HIDDEN]);
}

// ---------- host class registration form (5 stages) ----------
export const CREATE_HEADING = '차근차근, 클래스 완성하기';
async function stage(page, n) {
  await page.getByRole('navigation', { name: '클래스 등록 단계' }).getByRole('button', { name: new RegExp('^' + n + '\\. ') }).click();
  await page.locator('fieldset.registration-stage > legend', { hasText: new RegExp('^' + n + '\\. ') }).waitFor();
}
/** Fills the real registration wizard stage by stage. bands: [{label, minimum, capacity, anchor, days:['화','목'], count, start, end}] */
export async function fillCourseForm(t, actor, { title, description = 'E2E 시나리오용 클래스입니다.', category = '베이킹', region = '서울 강남구',
  address = 'E2E 상세주소 101호', price = 50000, closes, maxOpen = 1, method = 'POINTS', oneDay = false, bands }) {
  const page = await open(t, actor, '/host/new');
  await page.getByRole('heading', { name: CREATE_HEADING }).waitFor();
  // 1. 기본 정보 (class type first: changing it resets every candidate schedule)
  await stage(page, 1);
  await page.getByLabel('클래스 이름').fill(title);
  await page.getByLabel('카테고리').fill(category);
  await page.getByLabel('공개 지역').fill(region);
  await page.getByLabel('상세 주소').fill(address);
  await page.getByLabel('모든 후보 공통 수강료 (원)').fill(String(price));
  await page.getByLabel('클래스 유형').selectOption(oneDay ? 'one-day' : 'course');
  // 2. 사진·소개
  await stage(page, 2);
  await page.getByLabel('클래스 소개', { exact: true }).fill(description);
  // 4. 일정·모집 (3. 커리큘럼 is optional)
  await stage(page, 4);
  await page.getByLabel('공통 모집 마감 · 한국 시각').fill(closes);
  await page.getByLabel('등록 인원이 같은 배정안의 비교 방식').selectOption(method);
  for (let i = 1; i < bands.length; i++) await page.getByRole('button', { name: '수업 후보 추가' }).click();
  for (const [i, band] of bands.entries()) {
    // Candidate fieldsets sit inside the stage fieldset, so pick the inner one by its own legend.
    const box = page.locator('fieldset.registration-stage fieldset').filter({ has: page.locator(':scope > legend', { hasText: `수업 후보 ${i + 1}` }) });
    await box.getByLabel('후보 이름').fill(band.label);
    await box.getByLabel('최소 개설 인원').fill(String(band.minimum));
    await box.getByLabel('최대 정원').fill(String(band.capacity));
    await box.getByLabel(oneDay ? '수업 날짜' : '첫 수업일', { exact: true }).fill(band.anchor);
    if (!oneDay) {
      await box.getByLabel('총 회차').fill(String(band.count));
      for (const day of band.days) await box.getByRole('group', { name: '매주 수업 요일' }).getByRole('button', { name: day, exact: true }).click();
    }
    await box.getByLabel('시작 시간').last().fill(band.start);
    await box.getByLabel('종료 시간').last().fill(band.end);
    await box.getByRole('button', { name: /일정 미리보기/ }).click();
    if (band.overlapEdit) {
      // Edit one session so it overlaps the next one: the editor must refuse it.
      await box.getByRole('button', { name: '이 회차 수정' }).nth(band.overlapEdit.index).click();
      await box.getByLabel('변경 날짜').fill(band.overlapEdit.date);
      await box.getByLabel('시작 시간').last().fill(band.overlapEdit.start);
      await box.getByLabel('종료 시간').last().fill(band.overlapEdit.end);
      await box.getByRole('button', { name: '회차 변경 적용' }).click();
      return { page, editorError: await box.getByRole('alert').textContent().catch(() => null) };
    }
    await box.getByRole('button', { name: '후보 일정 확정' }).click();
  }
  await page.getByLabel('최대 개설 반 수').fill(String(maxOpen));
  return { page };
}
/** 5. 검토: opens the required student-screen preview, then submits. */
export async function submitCourseForm(page, { acceptWarning = true } = {}) {
  let dialog = null;
  page.once('dialog', d => { dialog = d.message(); acceptWarning ? d.accept() : d.dismiss(); });
  await stage(page, 5);
  await page.getByRole('button', { name: '수강생 화면 미리보기' }).click();
  await page.getByRole('heading', { name: '수강생 상세·신청 화면 미리보기' }).waitFor();
  const created = page.waitForResponse(r => r.url().endsWith('/api/host/ranked-courses') && r.request().method() === 'POST', { timeout: 6000 }).catch(() => null);
  await page.getByRole('button', { name: '등록하고 모집 시작' }).click();
  const response = await created;
  if (response?.status() === 201) await page.waitForURL(/#\/host\/courses\/\d+/, { timeout: 8000 }).catch(() => {});
  await page.waitForLoadState('networkidle').catch(() => {});
  const match = /#\/host\/courses\/(\d+)/.exec(page.url());
  return { response, status: response?.status() ?? null, courseId: match ? Number(match[1]) : null, dialog,
    alert: await page.locator('#registration-errors').first().textContent({ timeout: 800 }).catch(() => null) };
}
