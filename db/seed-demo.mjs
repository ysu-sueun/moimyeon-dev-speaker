import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { parseEnv } from 'node:util';

const require = createRequire(new URL('../e2e/package.json', import.meta.url));
const mysql = require('mysql2/promise');
const domain = 'demo.moimyeon.invalid';
// Shared login for these fictional local accounts only: Moimyeon-demo-26!
const passwordHash = '$2a$10$td66xTpn6yY.62y.mKNsxOyn15JFq5lfq/GDIroUG18Qwd.pZSQRq';
const catalog = [
  ['드로잉', ['다온 드로잉룸', '선과 여백'], ['서울 마포구','서울 성동구'], '관찰한 형태를 선과 색으로 옮겨 봅니다.', ['망원동 골목 어반 스케치','제철 과일 색연필 드로잉','연필로 그리는 반려동물 초상','동네 풍경 수채화 4주','식물 일러스트 기초','저녁 인물 크로키','펜으로 기록하는 여행 엽서']],
  ['향수', ['오후의 조향실', '향의 정원'], ['서울 성동구','서울 용산구'], '향료를 시향한 뒤 원하는 향의 조합을 기록합니다.', ['비 오는 날의 우디 향수','시트러스 퍼퓸 블렌딩','나만의 계절 향수 만들기','노트별 조향 입문 4주','포근한 패브릭 미스트','허브와 숲을 담은 룸 스프레이','두 사람의 시그니처 향']],
  ['목공', ['결 목공소', '나무의 시간'], ['서울 영등포구','경기 안양시'], '나뭇결에 맞춰 손으로 다듬고 오일로 마감합니다.', ['원목 티 코스터 만들기','작은 월넛 트레이','책상 위 원목 정리함','손공구 목공 입문 4주','오크 도마 만들기','작은 원목 선반 만들기','나무로 깎는 디저트 스푼']],
  ['도자기', ['온유 도예실', '흙빛 공방'], ['서울 마포구','경기 수원시'], '흙을 성형해 일상에서 사용할 기물을 빚습니다.', ['손으로 빚는 커피잔','토요일 물레 체험','흙으로 만드는 디저트 접시','물레 도예 기초 4주','여름빛 세라믹 화병','고양이 모양 수저받침','하루 한 잔, 손잡이 머그']],
  ['반지', ['은결 금속공방', '스튜디오 고리'], ['서울 종로구','서울 마포구'], '금속의 표면 질감을 고르고 작업한 뒤 광을 냅니다.', ['은반지 각인 원데이','실버 텍스처 반지','둘이 만드는 커플 링','금속공예 기초 4주','물결 무늬 실버 링','작은 스톤 포인트 반지','겹쳐 끼는 실버 밴드']],
  ['베이킹', ['모퉁이 오븐', '반죽의 계절'], ['서울 성동구','경기 안양시'], '재료를 계량하고 반죽 상태를 확인하며 직접 구워 봅니다.', ['레몬 마들렌과 글레이즈','제철 과일 타르트','겉바속촉 소금빵','홈베이킹 기본기 4주','작은 바스크 치즈케이크','초콜릿 휘낭시에','집에서 굽는 포카치아']],
  ['선물', ['소담 플라워', '종이 한 장'], ['서울 용산구','서울 영등포구'], '재료와 색을 골라 선물로 전할 작품을 완성합니다.', ['계절 꽃다발 포장','말린 꽃으로 리스 만들기','손글씨 선물 카드','계절 꽃꽂이 4주','작은 꽃 상자 만들기','리본과 포장지 워크숍','책상 위 미니 꽃병']],
  ['스포츠', ['숨 요가룸', '느린 움직임'], ['서울 마포구','경기 수원시'], '강사의 안내를 따라 개인의 움직임 범위에 맞춰 연습합니다.', ['토요일 아침 스트레칭','퇴근 후 초보 요가','몸을 푸는 호흡과 균형','요가 기초 자세 4주','오전 매트 필라테스','주말 어깨·등 가동성','저녁 회복 스트레칭']],
];
const day = 86400000;
const today = new Date(Date.now() + 9 * 3600000).toISOString().slice(0, 10);
const date = offset => new Date(Date.parse(today) + offset * day).toISOString().slice(0, 10);
const stamp = (offset, hour) => date(offset) + ' ' + String(hour).padStart(2, '0') + ':00:00';

if (!process.argv.includes('--apply')) {
  console.log('로컬 moimyeon DB에 가상 계정 64개, 클래스 56개, 신청 144개를 추가합니다. 실행: node db/seed-demo.mjs --apply');
  process.exit(0);
}
const env = parseEnv(await readFile(new URL('../.env', import.meta.url), 'utf8'));
if (!env.MYSQL_PASSWORD) throw new Error('.env의 MYSQL_PASSWORD가 필요합니다.');
const db = await mysql.createConnection({
  host: '127.0.0.1', port: 3307, database: 'moimyeon', user: 'moimyeon',
  password: env.MYSQL_PASSWORD, charset: 'utf8mb4', connectTimeout: 5000,
});
const insert = async (sql, values) => (await db.execute(sql, values))[0].insertId;
const addUser = (email, name, role, bio = null) => insert(
  'INSERT INTO users(email,password_hash,name,role,host_bio) VALUES (?,?,?,?,?)',
  [email + '@' + domain,passwordHash,name,role,bio]);
const totals = { hosts: 0, students: 0, courses: 0, candidates: 0, sessions: 0, applications: 0 };

try {
  const [[lock]] = await db.query("SELECT GET_LOCK('moimyeon:demo-catalog:v1', 8) AS acquired");
  if (lock.acquired !== 1) throw new Error('다른 시연 데이터 작업이 끝난 뒤 다시 실행하세요.');
  const [[existing]] = await db.execute('SELECT COUNT(*) AS n FROM users WHERE email LIKE ?', ['%@' + domain]);
  if (existing.n) {
    if (existing.n !== 64) throw new Error('기존 시연 계정 일부가 있어 중복 삽입을 중단했습니다.');
    console.log('시연 계정 64개가 이미 있습니다. 추가 기록을 만들지 않았습니다.');
  } else {
    await db.beginTransaction();
    const hosts = [];
    for (const [c, [category, studios]] of catalog.entries()) {
      for (const [h, name] of studios.entries()) {
        hosts.push(await addUser(`host${String(c*2+h+1).padStart(2,'0')}`, name, 'HOST',
          `${category} 수업을 진행합니다. 처음 해 보는 분도 재료와 도구부터 차근차근 안내합니다.`));
        totals.hosts++;
      }
    }
    const surnames = ['김','이','박','최','정','한','윤','서'];
    const names = ['서현','도윤','지민','유진','민재','하린'];
    const students = [];
    for (const surname of surnames) {
      for (const name of names) {
        students.push(await addUser('student' + String(students.length+1).padStart(2,'0'), surname+name,'USER'));
        totals.students++;
      }
    }
    for (let round=0;round<7;round++) {
      for (const [c,[category,,regions,intro,titles]] of catalog.entries()) {
        const index = round*8+c;
        const variety = (round+c)%7;
        const status = variety===0 ? 'CANCELLED' : variety===1 ? 'CONFIRMED' : 'RECRUITING';
        const recruiting = status==='RECRUITING';
        const closes = stamp(recruiting ? 2+(index%11) : -(1+index%4), 17);
        const price = round===5 && c===7 ? 0 : [35000,45000,65000,135000,89000,58000,105000][round]+c*1000;
        const description = intro+'\n\n[커리큘럼]\n도구 소개 → 강사 시연 → 개별 실습과 피드백\n\n[포함 항목]\n수업에 사용하는 기본 도구와 공용 재료\n\n[준비물·유의사항]\n수업 10분 전에 도착해 주세요. 시작 전 안내를 확인해 주세요.';
        const course = await insert('INSERT INTO courses(host_id,title,description,category,region,address_detail,price,min_capacity,max_capacity,status,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)',
          [hosts[c*2+round%2],titles[round],description,category,regions[(round+c)%2],'가상 공방 · 시연용 주소',price,2,6,status,stamp(-18+round,12)]);
        await insert('INSERT INTO ranked_recruitments(course_id,closes_at,max_open,method,decided_at,flow_version,phase,finalized_at) VALUES (?,?,?,?,?,2,?,?)',
          [course,closes,round%3===0?2:1,round%2?'LEXICOGRAPHIC':'POINTS',recruiting?null:closes,status,recruiting?null:closes]);
        const slots=[];
        for (let s=0;s<(index%6===0?3:2);s++) {
          const start=9+round*7+c+s*3;
          const hour=[10,14,19][(round+c+s)%3];
          const count=round===3?4:round===4?3:1;
          const slotState=recruiting?'OPEN':status==='CONFIRMED'&&s===0?'CONFIRMED':status==='CANCELLED'?'CANCELLED':'CLOSED';
          const slot=await insert('INSERT INTO course_slots(course_id,starts_at,ends_at,decision_at,status,active_count) VALUES (?,?,?,?,?,?)',
            [course,stamp(start,hour),stamp(start+(count-1)*7,hour+2),closes,slotState,slotState==='CONFIRMED'?2:0]);
          slots.push(slot);
          const weekday = '일월화수목금토'[new Date(Date.parse(date(start))).getUTCDay()];
          const period = hour<12?'오전':hour<18?'오후':'저녁';
          await insert('INSERT INTO ranked_candidates(slot_id,label,minimum,capacity) VALUES (?,?,2,6)',[slot,`${weekday}요일 ${period}반`]);
          totals.candidates++;
          for(let n=0;n<count;n++) {
            await insert('INSERT INTO ranked_sessions(slot_id,session_no,starts_at,ends_at) VALUES (?,?,?,?)',[slot,n+1,stamp(start+n*7,hour),stamp(start+n*7,hour+2)]);
            totals.sessions++;
          }
          if(slotState==='CANCELLED'||slotState==='CLOSED') {
            await insert('INSERT INTO ranked_decision_notes(slot_id,reason,decided_at) VALUES (?,?,?)',
              [slot,slotState==='CANCELLED'?'MINIMUM_NOT_MET':'NOT_SELECTED',closes]);
          }
        }
        const count = recruiting?3:status==='CONFIRMED'?2:1;
        for (let a=0;a<count;a++) {
          const assigned = status==='CONFIRMED'?slots[0]:null;
          const state=recruiting?'SUBMITTED':assigned?'REGISTERED':'UNPLACED';
          const student=students[(index*3+a)%students.length];
          const app=await insert('INSERT INTO ranked_applications(course_id,user_id,allow_move,state,assigned_slot_id,receive_proposals) VALUES (?,?,?,?,?,?)',[course,student,a!==2,state,assigned,a!==1]);
          const choices=recruiting?[slots[a%slots.length],slots[(a+1)%slots.length]]:[slots[0]];
          for (const [rank,slot] of choices.entries()) {
            await insert('INSERT INTO ranked_preferences(application_id,slot_id,preference_rank,auto_confirm) VALUES (?,?,?,?)',[app,slot,rank+1,rank===0 && (!recruiting||a!==2)]);
          }
          await insert('INSERT INTO ranked_payments(application_id,amount,state) VALUES (?,?,?)',[app,price,recruiting?'HELD':assigned?'ALLOCATED':'REFUNDED']);
          if(assigned) await insert('INSERT INTO ranked_assignment_events(application_id,to_slot_id,occurred_at) VALUES (?,?,?)',[app,assigned,closes]);
          totals.applications++;
        }
        totals.courses++;
      }
    }
    if (totals.courses !== 56 || totals.applications !== 144) throw new Error('예상 데이터 건수와 다릅니다.');
    await db.commit();
    console.log(JSON.stringify(totals));
  }
} catch (error) {
  await db.rollback();
  throw error;
} finally {
  await db.end();
}
