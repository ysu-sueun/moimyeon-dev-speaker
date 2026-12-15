// One command to start/stop the isolated Visual E2E stack on Windows, macOS and Linux.
//   node scripts/stack.mjs up      MySQL(3308)+mock-pg(19091) containers, backend(visual-e2e, 18080), frontend(15173)
//   node scripts/stack.mjs down    stop backend/frontend and the two e2e containers (data is kept)
//   node scripts/stack.mjs status  show what is running
//   node scripts/stack.mjs reset   delete E2E rows (moimyeon_e2e only) and the E2E PG ledger, explicitly
import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import { DATA_DIR, E2E_DIR, ENV_FILE, LEDGER_FILE, ROOT_DIR, loadConfig } from '../lib/config.mjs';

const WIN = process.platform === 'win32';
const LOG_DIR = path.join(DATA_DIR, 'logs');
const PID_FILE = path.join(DATA_DIR, 'pids.json');
const compose = ['compose', '-f', path.join(E2E_DIR, 'compose.e2e.yaml'), '--env-file', ENV_FILE];

// Windows: only .cmd shims (npm.cmd, mvn.cmd) need cmd.exe. Executables such as docker.exe and node.exe run
// without a shell, so paths with spaces ("C:\\Program Files\\nodejs\\node.exe", "학교 프로젝트 모음") stay intact.
// Arguments passed through cmd.exe are quoted for the same reason.
const winQuote = a => /[\s"&()^|<>%!]/.test(a) ? `"${a.replace(/"/g, '""')}"` : a;
function prepare(cmd, args) {
  return WIN && /\.cmd$/i.test(cmd) ? [winQuote(cmd), args.map(winQuote), true] : [cmd, args, false];
}
function run(cmd, args, options = {}) {
  const [c, a, shell] = prepare(cmd, args);
  const result = spawnSync(c, a, { stdio: 'inherit', ...options, shell });
  if (result.status !== 0) throw new Error(`${cmd} ${args.join(' ')} 실패 (exit ${result.status})`);
}
const portOpen = port => new Promise(resolve => {
  const socket = net.connect({ host: '127.0.0.1', port }, () => { socket.destroy(); resolve(true); });
  socket.on('error', () => resolve(false));
});
const sleep = ms => new Promise(r => setTimeout(r, ms));
const readPids = () => fs.existsSync(PID_FILE) ? JSON.parse(fs.readFileSync(PID_FILE, 'utf8')) : {};
const writePids = pids => fs.writeFileSync(PID_FILE, JSON.stringify(pids, null, 2));

function startDetached(name, cmd, args, cwd, env) {
  fs.mkdirSync(LOG_DIR, { recursive: true });
  const log = fs.openSync(path.join(LOG_DIR, name + '.log'), 'a');
  const [c, a, shell] = prepare(cmd, args);
  const child = spawn(c, a, { cwd, env: { ...process.env, ...env }, detached: true,
    stdio: ['ignore', log, log], shell, windowsHide: true });
  child.unref();
  const pids = readPids(); pids[name] = child.pid; writePids(pids);
  console.log(`  ${name} 시작 (pid ${child.pid}) · 로그 e2e/.data/logs/${name}.log`);
}

function kill(pid) {
  if (!pid) return;
  try {
    if (WIN) spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore' });
    else process.kill(-pid, 'SIGTERM');
  } catch { /* already stopped */ }
}

async function waitFor(label, check, seconds) {
  for (let i = 0; i < seconds; i++) {
    try { if (await check()) { console.log(`  ${label} 준비 완료 (${i}s)`); return; } } catch { /* retry */ }
    await sleep(1000);
  }
  throw new Error(`${label}가 ${seconds}초 안에 준비되지 않았습니다. e2e/.data/logs를 확인하세요.`);
}

async function controlInfo(config) {
  const r = await fetch(config.backendUrl + '/api/dev-e2e/info', { headers: { 'X-E2E-Token': config.controlToken } });
  return r.ok ? r.json() : null;
}

async function up() {
  const config = loadConfig();
  if (spawnSync('docker', ['info'], { stdio: 'ignore' }).status !== 0)
    throw new Error('Docker가 실행 중이 아닙니다. Docker Desktop을 먼저 켜 주세요.');
  fs.mkdirSync(path.join(DATA_DIR, 'mock-pg'), { recursive: true });
  console.log('1) 테스트 전용 MySQL·mock-pg 컨테이너 (moimyeon-e2e-gangsa 프로젝트)');
  const services = config.dbMode === 'shared' ? ['mock-pg-e2e'] : ['mysql-e2e', 'mock-pg-e2e'];
  run('docker', [...compose, 'up', '-d', '--wait', ...services]);

  console.log('2) 백엔드 (visual-e2e 프로필 + 제어 플래그)');
  if (await portOpen(config.backendPort)) console.log(`  포트 ${config.backendPort}이 이미 열려 있어 새로 시작하지 않습니다.`);
  else startDetached('backend', WIN ? 'mvn.cmd' : 'mvn',
    ['-q', 'spring-boot:run', '-Dspring-boot.run.profiles=visual-e2e'], path.join(ROOT_DIR, 'backend'), {
      MOIMYEON_DB_URL: config.dbUrlOverride || `jdbc:mysql://127.0.0.1:${config.dbPort}/${config.dbName}`,
      MOIMYEON_DB_USER: config.dbUser,
      MOIMYEON_DB_PASSWORD: config.dbPassword,
      MOIMYEON_MOCK_PG_URL: `http://127.0.0.1:${config.pgPort}`,
      MOIMYEON_MOCK_PG_TOKEN: config.pgToken,
      MOIMYEON_E2E_CONTROL: 'true',
      MOIMYEON_E2E_TOKEN: config.controlToken,
      MOIMYEON_E2E_BACKEND_PORT: String(config.backendPort),
    });

  console.log('3) 프론트엔드 (vite.e2e.config.ts)');
  const frontend = path.join(ROOT_DIR, 'frontend');
  if (!fs.existsSync(path.join(frontend, 'node_modules', 'vite'))) run(WIN ? 'npm.cmd' : 'npm', ['ci'], { cwd: frontend });
  if (await portOpen(config.frontendPort)) console.log(`  포트 ${config.frontendPort}이 이미 열려 있어 새로 시작하지 않습니다.`);
  else startDetached('frontend', process.execPath, [path.join('node_modules', 'vite', 'bin', 'vite.js'), '--config', 'vite.e2e.config.ts'],
    frontend, { E2E_BACKEND_PORT: String(config.backendPort), E2E_FRONTEND_PORT: String(config.frontendPort) });

  await waitFor('백엔드 제어 API', async () => !!(await controlInfo(config)), 240);
  await waitFor('프론트엔드', async () => (await fetch(config.frontendUrl)).ok, 60);
  const info = await controlInfo(config);
  console.log(`\n준비 완료\n  화면    ${config.frontendUrl}\n  백엔드  ${config.backendUrl} (스키마 ${info.schema}, 가상 시각 ${info.clock.now})`
    + `\n  MySQL   127.0.0.1:${config.dbPort} / ${config.dbName} (Workbench로 조회 가능)\n  모의 PG 127.0.0.1:${config.pgPort} · 장부 e2e/.data/mock-pg/payments.json`
    + '\n다음: npm run e2e:visual -- --scenario=ALL --slow=400');
}

async function down() {
  const pids = readPids();
  for (const name of ['frontend', 'backend']) if (pids[name]) { kill(pids[name]); console.log(`${name} 종료 (pid ${pids[name]})`); }
  writePids({});
  run('docker', [...compose, 'stop']);
  console.log('E2E 컨테이너를 멈췄습니다. 데이터(볼륨, 장부 파일)는 그대로 남아 있습니다.');
}

async function status() {
  const config = loadConfig();
  run('docker', [...compose, 'ps']);
  for (const [name, port] of [['backend', config.backendPort], ['frontend', config.frontendPort]])
    console.log(`${name} :${port} ${await portOpen(port) ? '실행 중' : '꺼짐'}`);
  const info = await controlInfo(config).catch(() => null);
  if (info) console.log('제어 API', JSON.stringify(info));
}

async function reset() {
  const config = loadConfig();
  const r = await fetch(config.backendUrl + '/api/dev-e2e/reset', { method: 'POST', headers: { 'X-E2E-Token': config.controlToken } });
  const body = await r.text();
  if (!r.ok) throw new Error('DB 초기화 거부/실패: ' + body);
  console.log('E2E DB 행 삭제:', JSON.parse(body).cleared.length, '개 테이블');
  run('docker', [...compose, 'stop', 'mock-pg-e2e']);
  if (fs.existsSync(LEDGER_FILE)) fs.rmSync(LEDGER_FILE);
  run('docker', [...compose, 'up', '-d', '--wait', 'mock-pg-e2e']);
  console.log('E2E 모의 PG 장부를 비웠습니다. 개발용 moimyeon DB와 장부는 건드리지 않았습니다.');
}

const command = process.argv[2];
const actions = { up, down, status, reset };
if (!actions[command]) { console.log('사용법: node scripts/stack.mjs up|down|status|reset'); process.exit(2); }
actions[command]().catch(error => { console.error('오류:', error.message); process.exit(1); });
