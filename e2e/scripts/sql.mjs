// Read-only result queries against the E2E schema (never the dev "moimyeon" schema).
//   npm run e2e:sql                      → recent accounts created by scenarios
//   npm run e2e:sql -- --email=a01-...   → one account
//   npm run e2e:sql -- --print           → just print the SQL examples (for MySQL Workbench / mysql CLI)
// 3b: recruitment/payment queries were removed. Booking request queries are added in step 8.
import { loadConfig } from '../lib/config.mjs';
import { Db } from '../lib/db.mjs';

const args = Object.fromEntries(process.argv.slice(2).map(a => { const [k, ...v] = a.replace(/^--/, '').split('='); return [k, v.length ? v.join('=') : true]; }));
const Q = {
  accounts: `SELECT id, email, name, role, created_at FROM users ORDER BY id DESC LIMIT 30`,
  account: `SELECT id, email, name, role, created_at FROM users WHERE email=?`,
};

if (args.print) {
  console.log('-- 접속: mysql -h 127.0.0.1 -P 3308 -u moimyeon_e2e -p moimyeon_e2e   (비밀번호는 e2e/.env.e2e 의 E2E_DB_PASSWORD)');
  for (const [name, sql] of Object.entries(Q)) console.log(`\n-- ${name}\n${sql.replace(/\?/g, ':value')};`);
  process.exit(0);
}

const config = loadConfig();
if (config.dbName !== 'moimyeon_e2e' && !args['allow-shared']) { console.error(`E2E 스키마가 아닙니다(${config.dbName}). 중단합니다.`); process.exit(2); }
const db = new Db(config);
try {
  if (args.email) console.table(await db.rows(Q.account, [String(args.email).toLowerCase()]));
  else {
    console.table(await db.rows(Q.accounts));
    console.log('자세히: npm run e2e:sql -- --email=<이메일>  |  --print');
  }
} finally { await db.close(); }
