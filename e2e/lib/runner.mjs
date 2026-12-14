// Visual E2E runner core: headed browser, one window (BrowserContext) per actor, HUD, pause/step control,
// three-layer verdicts (UI + API + MySQL) and failure preservation.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import readline from 'node:readline';
import { chromium } from 'playwright';
import { Control } from './control.mjs';
import { Db, ledger } from './db.mjs';
import { E2E_DIR } from './config.mjs';
import { HUD_SCRIPT } from './hud.mjs';

const sleep = ms => new Promise(r => setTimeout(r, ms));
const short = (value, max = 1500) => {
  const text = typeof value === 'string' ? value : JSON.stringify(value);
  return text && text.length > max ? text.slice(0, max) + '…' : text;
};
const redact = body => typeof body === 'string' ? body.replace(/(password[^&=:"]*["=:]+\s*"?)([^&"]+)/gi, '$1***') : body;
const fmtClock = c => c ? c.now.replace('T', ' ').slice(0, 19) + (c.frozen ? ' (고정)' : ' (흐름)') : '-';

export class Runner {
  constructor(options, config) {
    this.options = options;
    this.config = config;
    this.control = new Control(config);
    this.db = new Db(config);
    this.runId = new Date().toISOString().replace(/\D/g, '').slice(2, 14) + crypto.randomBytes(2).toString('hex');
    this.password = 'E2e!' + crypto.randomBytes(9).toString('base64url');
    this.resultDir = path.join(E2E_DIR, 'results', this.runId);
    this.paused = false;
    this.stepMode = !!options.step;
    this.waiters = [];
    this.quit = false;
    this.clockState = null;
    this.hud = {};
    this.actors = [];
    this.kept = [];
    this.results = [];
  }

  async start() {
    let info;
    try { info = await this.control.info(); }
    catch (error) {
      if (String(error?.cause?.code ?? error?.code) === 'ECONNREFUSED') {
        console.error(`\n백엔드(${this.config.backendUrl})가 꺼져 있습니다. 먼저 실행 환경을 켜 주세요:\n  npm run e2e:status   (상태 확인)\n  npm run e2e:up       (MySQL·모의 PG·백엔드·프론트 시작)\n`);
        process.exit(3);
      }
      throw error;
    }
    fs.mkdirSync(this.resultDir, { recursive: true });
    if (info.schema !== info.resetSchema && !this.options.allowShared)
      throw new Error(`백엔드가 '${info.schema}' 스키마에 연결돼 있습니다. 전용 '${info.resetSchema}'가 아니면 --allow-shared 없이 실행하지 않습니다.`);
    this.schema = info.schema;
    this.clockState = info.clock;
    this.browser = await chromium.launch({
      channel: this.options.browser === 'chromium' ? undefined : 'chrome',
      headless: !!this.options.headless, slowMo: this.options.slow,
      args: ['--window-size=1320,900'],
    });
    this.keys();
  }

  async stop() {
    if (process.stdin.isTTY) process.stdin.setRawMode?.(false);
    process.stdin.pause();
    await this.db.close().catch(() => {});
  }

  // ---------- pause / step control (terminal keys + HUD buttons) ----------
  keys() {
    if (!process.stdin.isTTY) return;
    readline.emitKeypressEvents(process.stdin);
    process.stdin.setRawMode(true);
    process.stdin.on('keypress', (_, key) => {
      if (key?.ctrl && key.name === 'c') { console.log('\n중단합니다 (브라우저는 그대로 둡니다).'); process.exit(130); }
      if (key?.name === 'p' || key?.name === 'space') this.command('pause');
      else if (key?.name === 'return' || key?.name === 'n') this.command('next');
      else if (key?.name === 's') { this.stepMode = !this.stepMode; console.log(`단계별 일시정지 ${this.stepMode ? '켬' : '끔'}`); }
      else if (key?.name === 'q') { this.quit = true; this.command('next'); console.log('현재 시나리오 후 종료합니다.'); }
    });
  }
  command(cmd) {
    if (cmd === 'pause') { this.paused = !this.paused; console.log(this.paused ? '⏸ 일시정지 (p 또는 HUD ▶로 재개)' : '▶ 재개'); }
    if (cmd === 'next' || (cmd === 'pause' && !this.paused)) { const w = this.waiters; this.waiters = []; w.forEach(r => r()); }
    this.pushHud();
  }
  waitSignal() { return new Promise(r => this.waiters.push(r)); }
  async gate(label) {
    if (this.stepMode) {
      this.hud.notice = '다음 단계 대기 · Enter 또는 HUD [다음]';
      if (process.stdin.isTTY) console.log(`  ⏭  [Enter] ${label}`);
      await this.pushHud();
      await this.waitSignal();
      this.hud.notice = '';
    }
    while (this.paused) { this.hud.notice = '일시정지 중 · p 또는 HUD [재개]'; await this.pushHud(); await this.waitSignal(); }
    this.hud.notice = '';
  }

  // ---------- HUD ----------
  hudFor(actor) { return { ...this.hud, actor: actor?.label ?? '-', clock: fmtClock(this.clockState), paused: this.paused }; }
  async pushHud() {
    await Promise.all(this.actors.map(a => a.page.evaluate(s => window.__e2eHud?.render(s), this.hudFor(a)).catch(() => {})));
  }

  // ---------- clock ----------
  async applyClock(state) {
    this.clockState = state.clock ?? state;
    const at = new Date(this.clockState.now.slice(0, 23) + '+09:00');
    // Keep the browser's Date.now() on the same virtual time; some screens compute deadlines on the client.
    await Promise.all(this.actors.map(a => a.context.clock.setFixedTime(at).catch(() => {})));
    await this.pushHud();
  }

  // ---------- scenario execution ----------
  async run(definitions) {
    for (const [index, def] of definitions.entries()) {
      if (this.quit) break;
      const t = new ScenarioContext(this, def, index, definitions.length);
      await t.execute();
      this.results.push(t.result);
      if (t.result.status !== 'PASS') await this.onFailure(t);
      else if (!this.options.keepOpen) await t.closeActors();
    }
    return this.results;
  }

  async onFailure(t) {
    this.kept.push(...t.actors);
    const prompt = !this.options.headless && process.stdin.isTTY && this.options.pauseOnFail;
    if (!prompt) return;
    this.hud.notice = '실패 화면 유지 중 · Enter: 다음 시나리오 / q: 종료';
    await this.pushHud();
    console.log('  ⛔ 실패 화면을 유지합니다. Enter: 다음 시나리오 진행, q: 여기서 종료 (창은 닫지 않음)');
    await this.waitSignal();
    this.hud.notice = '';
  }
}

export class ScenarioContext {
  constructor(runner, def, index, total) {
    this.runner = runner; this.def = def; this.id = def.id; this.actors = [];
    this.index = index; this.total = total;
    this.courses = new Set();
    this.result = { id: def.id, group: def.group, name: def.name, status: 'RUN', checks: [], steps: [], error: null,
      started: new Date().toISOString() };
    this.stepNo = 0;
    this.db = runner.db; this.control = runner.control; this.config = runner.config;
  }
  get password() { return this.runner.password; }
  email(role) { return `${this.id.toLowerCase()}-${role}-${this.runner.runId}@e2e.test`.replace(/[^a-z0-9@.\-]/g, '-'); }
  ledger() { return ledger(); }
  trackCourse(id) { this.courses.add(Number(id)); return Number(id); }

  setHud(fields) {
    Object.assign(this.runner.hud, {
      id: this.id, name: this.def.name, progress: `${this.def.group} · ${this.index + 1}/${this.runner.options.total ?? this.total}`,
      checks: this.result.checks, ...fields,
    });
    return this.runner.pushHud();
  }

  async execute() {
    const started = Date.now();
    console.log(`\n▶ [${this.id}] ${this.def.name}`);
    await this.setHud({ badge: 'RUN', badgeText: '진행 중', step: '준비', expect: '-', expectKind: 'ok', stepNo: 0 });
    try {
      await this.def.run(this);
    } catch (error) {
      this.result.error = String(error?.stack ?? error);
      console.log(`  ✘ 예기치 않은 오류: ${String(error?.message ?? error).split('\n')[0]}`);
    }
    const failed = this.result.checks.filter(c => !c.ok);
    const layers = new Set(this.result.checks.map(c => c.layer));
    const missing = ['UI', 'API', 'DB'].filter(l => !layers.has(l));
    if (missing.length) this.result.incomplete = `검증 계층 누락: ${missing.join(', ')}`;
    this.result.status = !this.result.error && !failed.length && !missing.length ? 'PASS' : 'FAIL';
    this.result.durationMs = Date.now() - started;
    await this.setHud({ badge: this.result.status, badgeText: this.result.status, step: this.result.status === 'PASS'
      ? `통과 · 확인 ${this.result.checks.length}건 (UI/API/DB 모두 일치)`
      : `실패 · 불일치 ${failed.length}건${this.result.error ? ' + 오류' : ''}${missing.length ? ' + ' + this.result.incomplete : ''}` });
    console.log(`  ${this.result.status === 'PASS' ? '✅ PASS' : '❌ FAIL'} (${(this.result.durationMs / 1000).toFixed(1)}s, 확인 ${this.result.checks.length}건${failed.length ? `, 불일치 ${failed.length}건` : ''})`);
    if (this.result.status !== 'PASS') await this.preserveFailure(failed);
  }

  /** Saves screenshots, recent API traffic, DB rows and the PG ledger for every actor of a failed scenario. */
  async preserveFailure(failed) {
    const dir = path.join(this.runner.resultDir, this.id);
    fs.mkdirSync(dir, { recursive: true });
    for (const a of this.actors) await a.page.screenshot({ path: path.join(dir, `${a.key}.png`), fullPage: true }).catch(() => {});
    const db = {};
    for (const id of this.courses) {
      db[id] = { course: await this.db.course(id).catch(e => String(e)), students: {} };
      for (const a of this.actors) if (a.email) db[id].students[a.label] = await this.db.student(id, a.email).catch(e => String(e));
    }
    const failure = { scenario: this.id, name: this.def.name, failedChecks: failed, error: this.result.error,
      incomplete: this.result.incomplete, steps: this.result.steps, clock: this.runner.clockState,
      relatedFiles: this.def.files ?? [], network: Object.fromEntries(this.actors.map(a => [a.label, a.net.slice(-40)])),
      db, ledger: this.ledgerFor(db) };
    fs.writeFileSync(path.join(dir, 'failure.json'), JSON.stringify(failure, null, 2));
    console.log(`  ↳ 실패 기록: e2e/results/${this.runner.runId}/${this.id}/ (스크린샷·API 요청/응답·DB 행·PG 장부)`);
    for (const c of failed.slice(0, 6)) console.log(`     ✘ ${c.layer} ${c.label}: 기대 ${c.expected} / 실제 ${c.actual}`);
    if (this.def.files?.length) console.log(`     관련 파일: ${this.def.files.join(', ')}`);
  }
  ledgerFor(db) {
    const ids = new Set(Object.values(db).flatMap(c => Object.values(c.students ?? {}).flatMap(s => s?.checkouts?.map(x => x.id) ?? [])));
    return Object.fromEntries(Object.entries(this.ledger()).filter(([id]) => ids.has(id)));
  }

  // ---------- actors ----------
  async actor(key, label, { email } = {}) {
    const r = this.runner;
    const context = await r.browser.newContext({ viewport: { width: 1300, height: 820 }, locale: 'ko-KR', timezoneId: 'Asia/Seoul' });
    const actor = { key, label, email, context, net: [], scenario: this };
    await context.addInitScript(HUD_SCRIPT);
    await context.exposeBinding('__e2eHudPull', () => r.hudFor(actor));
    await context.exposeBinding('__e2eCommand', (_, cmd) => r.command(cmd));
    if (r.clockState) await context.clock.setFixedTime(new Date(r.clockState.now.slice(0, 23) + '+09:00'));
    const page = await context.newPage();
    actor.page = page;
    page.on('response', async response => {
      const url = response.url();
      if (!url.includes('/api/') || url.includes('/auth/csrf')) return;
      const request = response.request();
      let body = null;
      try { body = await response.text(); } catch { /* streamed/aborted */ }
      actor.net.push({ at: new Date().toISOString(), method: request.method(), url: url.replace(this.config.frontendUrl, ''),
        status: response.status(), request: short(redact(request.postData() ?? '')), response: short(body) });
      if (actor.net.length > 200) actor.net.shift();
    });
    page.on('dialog', d => { actor.lastDialog = d.message(); });
    this.actors.push(actor);
    r.actors.push(actor);
    await page.goto(this.config.frontendUrl + '/#/');
    await this.focus(actor);
    return actor;
  }
  async focus(actor) {
    await actor.page.bringToFront().catch(() => {});
    this.runner.hud.actor = actor.label;
    await this.runner.pushHud();
  }
  async closeActors() {
    for (const a of this.actors) {
      this.runner.actors = this.runner.actors.filter(x => x !== a);
      await a.context.close().catch(() => {});
    }
  }

  // ---------- steps & checks ----------
  /**
   * One visible step. expect: what should happen (HUD). kind 'error' marks an intended rejection.
   */
  async step(description, { expect = '정상 처리', kind = 'ok', actor } = {}, fn) {
    this.stepNo++;
    await this.runner.gate(`[${this.id}] ${this.stepNo}. ${description}`);
    if (actor) await this.focus(actor);
    await this.setHud({ stepNo: this.stepNo, step: description, expect, expectKind: kind });
    console.log(`  ${this.stepNo}. ${description}${kind === 'error' ? '  (의도된 오류)' : ''}`);
    const entry = { no: this.stepNo, description, expect, kind, at: this.runner.clockState?.now };
    this.result.steps.push(entry);
    try { return fn ? await fn() : undefined; }
    catch (error) { entry.error = String(error?.message ?? error); throw error; }
  }

  /** Records one comparison. mode: eq | includes | truthy | notIncludes | lte | gte */
  check(layer, label, actual, expected, mode = 'eq') {
    const a = actual === undefined ? null : actual;
    const ok = mode === 'eq' ? JSON.stringify(a) === JSON.stringify(expected)
      : mode === 'includes' ? String(a ?? '').includes(String(expected))
      : mode === 'notIncludes' ? !String(a ?? '').includes(String(expected))
      : mode === 'truthy' ? !!a
      : mode === 'falsy' ? !a
      : mode === 'lte' ? Number(a) <= Number(expected)
      : mode === 'gte' ? Number(a) >= Number(expected) : false;
    const record = { layer, label, ok, expected: short(mode === 'eq' ? expected : `${mode} ${JSON.stringify(expected)}`, 200),
      actual: short(a, 300), step: this.stepNo };
    this.result.checks.push(record);
    console.log(`     ${ok ? '✔' : '✘'} ${layer} · ${label}${ok ? '' : `  기대 ${record.expected} / 실제 ${record.actual}`}`);
    this.runner.pushHud();
    return ok;
  }
  ui(label, actual, expected, mode) { return this.check('UI', label, actual, expected, mode); }
  api(label, actual, expected, mode) { return this.check('API', label, actual, expected, mode); }
  dbCheck(label, actual, expected, mode) { return this.check('DB', label, actual, expected, mode); }

  async verify(title, fn) {
    await this.setHud({ step: '검증 · ' + title });
    await fn();
  }

  // ---------- control API ----------
  async setClock(at, { sweep = false } = {}) {
    await this.runner.applyClock(await this.control.set(at, true));
    if (sweep) await this.sweep();
  }
  async advance(amount) { await this.runner.applyClock(await this.control.advance(amount)); }
  async sweep() {
    // Sweep decides at most 20 due classes per run; repeat until this scenario's classes that are due are decided.
    for (let i = 0; i < 10; i++) {
      await this.runner.applyClock(await this.control.sweep());
      const pending = await this.db.value(`SELECT COUNT(*) FROM ranked_recruitments WHERE decided_at IS NULL AND closes_at<=?
        AND course_id IN (${[...this.courses].join(',') || 0})`, [this.runner.clockState.now.slice(0, 19).replace('T', ' ')]);
      if (!Number(pending)) break;
    }
  }
  async pump(rounds = 1, advanceSeconds = 0) {
    const result = await this.control.pump(rounds, advanceSeconds);
    await this.runner.applyClock(result);
    return result;
  }
  /** Leaves only this scenario's payment requests in the worker queue (older runs' leftovers are drained first). */
  async isolateQueue() {
    const due = await this.db.value(`SELECT COUNT(*) FROM gateway_checkouts WHERE state IN ('PENDING','UNKNOWN','PAID','REFUND_PENDING')`);
    if (!Number(due)) return;
    await this.control.set('2099-12-31T00:00:00', true);
    for (let i = 0; i < 300; i++) if (!(await this.control.pump(1)).processed) break;
  }

  // ---------- real HTTP as an actor (same cookies as its browser window, CSRF included) ----------
  async http(actor, method, apiPath, body, { form = false } = {}) {
    const request = actor.context.request;
    const url = this.config.frontendUrl + '/api' + apiPath;
    const headers = {};
    if (method !== 'GET') {
      const csrf = await (await request.get(this.config.frontendUrl + '/api/auth/csrf')).json();
      headers[csrf.header] = csrf.token;
    }
    const options = { method, headers };
    if (body !== undefined) form ? options.form = body : options.data = body;
    const response = await request.fetch(url, options);
    const text = await response.text();
    let json = null; try { json = text ? JSON.parse(text) : null; } catch { /* not json */ }
    actor.net.push({ at: new Date().toISOString(), method, url: '/api' + apiPath, status: response.status(),
      request: short(redact(form ? new URLSearchParams(body).toString() : JSON.stringify(body ?? ''))), response: short(text), via: 'runner' });
    return { status: response.status(), body: json ?? text };
  }
  get(actor, p) { return this.http(actor, 'GET', p); }
  post(actor, p, body = {}) { return this.http(actor, 'POST', p, body); }

  async wait(ms) { await sleep(ms); }
}
