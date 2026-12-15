// Page actions and readers. Selectors follow visible labels/roles (what a person sees), not CSS internals,
// so small markup changes do not break scenarios.
// 3b: class detail / apply panel / class registration helpers were removed with the recruitment screens.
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
