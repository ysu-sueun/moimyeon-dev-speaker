// Read-only result queries against the E2E schema (never the dev "moimyeon" schema).
//   npm run e2e:sql                      → recent classes created by scenarios
//   npm run e2e:sql -- --course=12       → one class: recruitment, candidates, applications, payments, offers
//   npm run e2e:sql -- --email=a01-...   → one account and its checkouts
//   npm run e2e:sql -- --checkouts       → latest PG requests with the mock-pg ledger attempts
//   npm run e2e:sql -- --print           → just print the SQL examples (for MySQL Workbench / mysql CLI)
import fs from 'node:fs';
import { LEDGER_FILE, loadConfig } from '../lib/config.mjs';
import { Db } from '../lib/db.mjs';

const args = Object.fromEntries(process.argv.slice(2).map(a => { const [k, ...v] = a.replace(/^--/, '').split('='); return [k, v.length ? v.join('=') : true]; }));
const Q = {
  courses: `SELECT c.id, c.title, c.status, r.phase, r.closes_at, r.decided_at
  FROM courses c LEFT JOIN ranked_recruitments r ON r.course_id=c.id ORDER BY c.id DESC LIMIT 30`,
  candidates: `SELECT s.id slot_id, k.label, s.status, s.active_count, k.minimum, k.capacity, n.reason
  FROM course_slots s JOIN ranked_candidates k ON k.slot_id=s.id
  LEFT JOIN ranked_decision_notes n ON n.slot_id=s.id WHERE s.course_id=? ORDER BY s.id`,
  applications: `SELECT a.id, u.email, a.state, k.label assigned, p.state payment, a.allow_move, a.receive_proposals
  FROM ranked_applications a JOIN users u ON u.id=a.user_id LEFT JOIN ranked_candidates k ON k.slot_id=a.assigned_slot_id
  LEFT JOIN ranked_payments p ON p.application_id=a.id WHERE a.course_id=? ORDER BY a.id`,
  offers: `SELECT o.id, u.email, k.label target, o.state, o.expires_at FROM ranked_offers o
  JOIN ranked_applications a ON a.id=o.application_id JOIN users u ON u.id=a.user_id
  JOIN ranked_candidates k ON k.slot_id=o.target_slot_id WHERE a.course_id=? ORDER BY o.id`,
  checkoutsOfCourse: `SELECT g.id, u.email, g.scenario, g.state, g.attempts, g.last_error, g.created_at
  FROM gateway_checkouts g JOIN users u ON u.id=g.user_id WHERE g.course_id=? ORDER BY g.created_at, g.id`,
  account: `SELECT id, email, name, role, created_at FROM users WHERE email=?`,
  checkoutsOfUser: `SELECT g.id, g.course_id, g.scenario, g.state, g.attempts, g.last_error FROM gateway_checkouts g
  JOIN users u ON u.id=g.user_id WHERE u.email=? ORDER BY g.created_at DESC`,
  latestCheckouts: `SELECT g.id, g.course_id, u.email, g.scenario, g.state, g.attempts, g.last_error
  FROM gateway_checkouts g JOIN users u ON u.id=g.user_id ORDER BY g.created_at DESC, g.id DESC LIMIT 20`,
};

if (args.print) {
  console.log('-- 접속: mysql -h 127.0.0.1 -P 3308 -u moimyeon_e2e -p moimyeon_e2e   (비밀번호는 e2e/.env.e2e 의 E2E_DB_PASSWORD)');
  for (const [name, sql] of Object.entries(Q)) console.log(`\n-- ${name}\n${sql.replace(/\?/g, ':value')};`);
  process.exit(0);
}

const config = loadConfig();
if (config.dbName !== 'moimyeon_e2e' && !args['allow-shared']) { console.error(`E2E 스키마가 아닙니다(${config.dbName}). 중단합니다.`); process.exit(2); }
const db = new Db(config);
const ledger = fs.existsSync(LEDGER_FILE) ? JSON.parse(fs.readFileSync(LEDGER_FILE, 'utf8')) : {};
const withLedger = rows => rows.map(r => ({ ...r, pg_state: ledger[r.id]?.state ?? null,
  pg_charge: ledger[r.id]?.chargeAttempts ?? null, pg_refund: ledger[r.id]?.refundAttempts ?? null }));
try {
  if (args.course) {
    const id = Number(args.course);
    for (const name of ['candidates', 'applications', 'offers']) { console.log(`\n# ${name}`); console.table(await db.rows(Q[name], [id])); }
    console.log('\n# checkouts (+ mock-pg 장부)'); console.table(withLedger(await db.rows(Q.checkoutsOfCourse, [id])));
  } else if (args.email) {
    console.table(await db.rows(Q.account, [String(args.email).toLowerCase()]));
    console.table(withLedger(await db.rows(Q.checkoutsOfUser, [String(args.email).toLowerCase()])));
  } else if (args.checkouts) {
    console.table(withLedger(await db.rows(Q.latestCheckouts)));
  } else {
    console.table(await db.rows(Q.courses));
    console.log('자세히: npm run e2e:sql -- --course=<id>  |  --email=<이메일>  |  --checkouts  |  --print');
  }
} finally { await db.close(); }
