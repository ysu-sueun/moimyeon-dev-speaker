// Visual E2E runner CLI.
//   npm run e2e:visual -- --scenario=ALL --slow=400
//   npm run e2e:visual -- --scenario=PG --step
//   npm run e2e:visual -- --scenario=W03,F03 --slow=800
// Options: --scenario=ALL|AUTH|COURSE|PG|WORKFLOW|W|F|<ID,...>  --slow=<ms>  --step  --headless  --keep-open
//          --no-pause-on-fail  --reset  --methods=FILE|POINTS,LEXICOGRAPHIC  --list  --close  --allow-shared
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { E2E_DIR, loadConfig } from './lib/config.mjs';
import { Runner } from './lib/runner.mjs';

const args = Object.fromEntries(process.argv.slice(2).map(a => {
  const [k, ...v] = a.replace(/^--/, '').split('=');
  return [k, v.length ? v.join('=') : true];
}));
const GROUPS = { AUTH: 'AUTH', G1: 'AUTH', COURSE: 'COURSE', G2: 'COURSE', PG: 'PG', PG_ERRORS: 'PG', G3: 'PG', WORKFLOW: 'WORKFLOW', G4: 'WORKFLOW' };

const modules = ['g1-auth', 'g2-course', 'g3-pg', 'g4-workflow'];
const all = [];
for (const name of modules) {
  const mod = await import(`./scenarios/${name}.mjs`);
  all.push(...(typeof mod.default === 'function' ? await mod.default(args) : mod.default));
}

if (args.list) {
  for (const s of all) console.log(`${s.id.padEnd(16)} ${s.group.padEnd(9)} ${s.name}`);
  process.exit(0);
}

const wanted = String(args.scenario ?? 'ALL').toUpperCase().split(',').map(s => s.trim()).filter(Boolean);
const selected = all.filter(s => wanted.some(w => w === 'ALL' || GROUPS[w] === s.group || w === s.id.toUpperCase()
  || (w === 'W' && /^W\d/.test(s.id)) || (w === 'F' && /^F\d/.test(s.id))));
if (!selected.length) { console.error('선택된 시나리오가 없습니다. --list로 ID를 확인하세요.'); process.exit(2); }

const config = loadConfig();
if (args.reset) {
  const r = spawnSync(process.execPath, [path.join(E2E_DIR, 'scripts', 'stack.mjs'), 'reset'], { stdio: 'inherit' });
  if (r.status !== 0) process.exit(r.status ?? 1);
}
const options = {
  slow: Number(args.slow ?? 250), step: !!args.step, headless: !!args.headless, keepOpen: !!args['keep-open'],
  pauseOnFail: !args['no-pause-on-fail'], allowShared: !!args['allow-shared'], browser: args.browser, total: selected.length,
};
const runner = new Runner(options, config);
console.log(`Visual E2E · 실행 ${runner.runId} · 시나리오 ${selected.length}개 · slowMo ${options.slow}ms${options.step ? ' · 단계별 일시정지' : ''}`);
if (process.stdin.isTTY) console.log('키: p=일시정지/재개, Enter=다음 단계, s=단계 모드 전환, q=현재 시나리오 후 종료');
await runner.start();
let results = [];
try {
  results = await runner.run(selected);
} finally {
  const pass = results.filter(r => r.status === 'PASS').length;
  const summary = { runId: runner.runId, schema: runner.schema, finished: new Date().toISOString(), options,
    total: results.length, pass, fail: results.length - pass,
    results: results.map(r => ({ id: r.id, group: r.group, name: r.name, status: r.status, checks: r.checks.length,
      failed: r.checks.filter(c => !c.ok), error: r.error?.split('\n')[0] ?? null, incomplete: r.incomplete ?? null, durationMs: r.durationMs })) };
  fs.mkdirSync(runner.resultDir, { recursive: true });
  fs.writeFileSync(path.join(runner.resultDir, 'summary.json'), JSON.stringify(summary, null, 2));
  const md = [`# Visual E2E 결과 ${runner.runId}`, '', `스키마 ${runner.schema} · ${pass}/${results.length} 통과`, '',
    '| ID | 묶음 | 시나리오 | 결과 | 확인 | 비고 |', '|---|---|---|---|---|---|',
    ...summary.results.map(r => `| ${r.id} | ${r.group} | ${r.name} | ${r.status} | ${r.checks} | ${[
      ...r.failed.slice(0, 3).map(c => `${c.layer} ${c.label}: 기대 ${c.expected} / 실제 ${c.actual}`),
      r.error, r.incomplete].filter(Boolean).join('<br>').replace(/\|/g, '\\|')} |`)].join('\n');
  fs.writeFileSync(path.join(runner.resultDir, 'summary.md'), md + '\n');
  console.log(`\n결과 ${pass}/${results.length} 통과 · e2e/results/${runner.runId}/summary.md`);
  for (const r of summary.results.filter(r => r.status !== 'PASS')) console.log(`  ❌ ${r.id} ${r.name}`);
  if (!options.headless && process.stdin.isTTY && !args.close) {
    console.log('브라우저를 열어 둡니다. 확인이 끝나면 Enter를 누르세요.');
    await runner.waitSignal();
  }
  await runner.stop();
  if (options.headless || args.close || !process.stdin.isTTY) await runner.browser?.close().catch(() => {});
  process.exit(results.length && pass === results.length ? 0 : 1);
}
