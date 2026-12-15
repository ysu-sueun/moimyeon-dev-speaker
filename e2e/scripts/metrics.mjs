// 8a: E2E 데이터 전체(지금까지 쌓인 모든 실행)에 대한 섭외 불변식. 읽기 전용, E2E 전용 스키마에서만 실행한다.
//   npm run e2e:metrics            → 표 출력, 위반이 있으면 종료 코드 1
// ① 같은 강사 이중 확정 쌍(시간 겹침 / 이동 여유까지 겹침)
// ② 유효한 확정 시간(±이동 여유)과 겹치는데 아직 열려 있는 희망 일정(대기 요청) — 수락 시 자동 마감·생성 시 409가 맞다면 0
// 이동 여유는 backend application.properties 의 moimyeon.booking.travel-buffer 를 읽는다.
import fs from 'node:fs';
import path from 'node:path';
import { loadConfig, ROOT_DIR } from '../lib/config.mjs';
import { Db } from '../lib/db.mjs';

const props = fs.readFileSync(path.join(ROOT_DIR, 'backend/src/main/resources/application.properties'), 'utf8');
const buffer = props.match(/^moimyeon\.booking\.travel-buffer=(\d+)m\s*$/m);
if (!buffer) { console.error('travel-buffer 값을 분 단위(예: 30m)로 읽지 못했습니다.'); process.exit(2); }
const minutes = Number(buffer[1]);

const config = loadConfig();
if (config.dbName !== 'moimyeon_e2e') { console.error(`E2E 스키마가 아닙니다(${config.dbName}). 중단합니다.`); process.exit(2); }
const db = new Db(config);
try {
  const pair = (gap) => `SELECT COUNT(*) FROM bookings a JOIN bookings b ON a.instructor_id = b.instructor_id AND a.id < b.id
    WHERE a.status <> 'CANCELLED' AND b.status <> 'CANCELLED'
      AND a.starts_at < b.ends_at + INTERVAL ${gap} MINUTE AND b.starts_at < a.ends_at + INTERVAL ${gap} MINUTE`;
  const openOverlap = `SELECT COUNT(*) FROM booking_request_slots s JOIN booking_requests r ON r.id = s.request_id
    JOIN bookings b ON b.instructor_id = s.instructor_id AND b.status <> 'CANCELLED' AND b.request_id <> s.request_id
    WHERE r.status = 'PENDING' AND s.status = 'OPEN'
      AND s.starts_at < b.ends_at + INTERVAL ${minutes} MINUTE AND b.starts_at < s.ends_at + INTERVAL ${minutes} MINUTE`;
  const rows = [
    ['확정 일정(취소 제외)', Number(await db.value("SELECT COUNT(*) FROM bookings WHERE status <> 'CANCELLED'")), null],
    ['확정이 있는 강사', Number(await db.value("SELECT COUNT(DISTINCT instructor_id) FROM bookings WHERE status <> 'CANCELLED'")), null],
    ['섭외 요청', Number(await db.value('SELECT COUNT(*) FROM booking_requests')), null],
    ['① 같은 강사 이중 확정 쌍(시간 겹침)', Number(await db.value(pair(0))), 0],
    [`① 같은 강사 이동 여유(${minutes}분) 침범 쌍(겹침 포함)`, Number(await db.value(pair(minutes))), 0],
    ['② 확정 시간(±여유)과 겹치는데 열려 있는 희망 일정', Number(await db.value(openOverlap)), 0],
  ];
  for (const s of await db.rows('SELECT status, COUNT(*) n FROM booking_requests GROUP BY status ORDER BY status'))
    rows.splice(3, 0, [`  요청 상태 ${s.status}`, Number(s.n), null]);
  console.log(`E2E 스키마 ${config.dbName} 전체 섭외 불변식 (이동 여유 ${minutes}분)`);
  console.table(rows.map(([지표, 값, 기대]) => ({ 지표, 값, 기대: 기대 ?? '-', 판정: 기대 === null ? '' : 값 === 기대 ? '통과' : '위반' })));
  process.exitCode = rows.some(([, v, e]) => e !== null && v !== e) ? 1 : 0;
} finally { await db.close(); }
