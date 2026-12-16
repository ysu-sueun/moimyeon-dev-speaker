// 강사 섭외 데모 데이터 (8b, 결정 020). 로컬 moimyeon DB(127.0.0.1:3307)와 백엔드(기본 http://127.0.0.1:8080)가 켜져 있어야 한다.
//   node db/seed-demo.mjs                     → 무엇을 넣는지 보여 주기만 함
//   node db/seed-demo.mjs --apply             → 데이터 넣기 (이미 있으면 건너뜀)
//   node db/seed-demo.mjs --measure           → HTTP로 강사 검색 응답 시간 재기 (--apply 와 함께 써도 됨)
//   --api=http://127.0.0.1:8080  백엔드 주소,  --bulk=988  이름 붙은 강사 12명 외에 더 넣을 강사 수(합계 1,000명)
// 넣는 방법: 계정·강사 프로필·가능 시간·외부 일정은 SQL 한 트랜잭션(빠르게 1,000명), 섭외 요청과 수락·거절·취소는
// 실제 API를 불러 만든다(상태·이력·잠금이 서비스 규칙 그대로 남도록). 지우는 기능은 없다.
// mysql2 는 e2e 폴더에 이미 있는 것을 빌려 쓴다(새 라이브러리 없음): 처음이면 e2e 에서 npm ci.
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { parseEnv } from 'node:util';

const require = createRequire(new URL('../e2e/package.json', import.meta.url));
const args = Object.fromEntries(process.argv.slice(2).map(a => { const [k, ...v] = a.replace(/^--/, '').split('='); return [k, v.length ? v.join('=') : true]; }));
const API = String(args.api ?? 'http://127.0.0.1:8080').replace(/\/$/, '');
const BULK = Number(args.bulk ?? 988);
const DOMAIN = 'booking.demo.moimyeon.invalid';
// 데모 전용 비밀번호와 그 BCrypt 값(옛 시드와 같은 값, README에 적힌 시연용). 실제 서비스 계정에 쓰지 않는다.
const DEMO_PASSWORD = 'Moimyeon-demo-26!';
const DEMO_HASH = '$2a$10$td66xTpn6yY.62y.mKNsxOyn15JFq5lfq/GDIroUG18Qwd.pZSQRq';

// ---------- 날짜: 한국 시각 기준 오늘. 요청은 최소 3일 뒤(min-lead-days)여야 해서 7일 뒤 이후 첫 월요일(MON)을 기준으로 잡는다 ----------
const DAY = 86_400_000;
const today = new Date(Date.now() + 9 * 3_600_000).toISOString().slice(0, 10);
const plus = (date, n) => new Date(Date.parse(date + 'T00:00:00Z') + n * DAY).toISOString().slice(0, 10);
const isoWeekday = date => (new Date(date + 'T00:00:00Z').getUTCDay() + 6) % 7 + 1;   // 월=1 … 일=7 (서버와 같음)
const MON = (() => { let d = plus(today, 7); while (isoWeekday(d) !== 1) d = plus(d, 1); return d; })();
const at = (date, time) => `${date}T${time}:00`;
const dbAt = (date, time) => `${date} ${time}:00`;

// ---------- 이름 붙은 강사 12명 (화면 시연용). blocks: [종류, MON 기준 날짜 차이, 시작, 종료, 메모] ----------
const WEEKDAYS = [1, 2, 3, 4, 5];
const rules = (days, ...ranges) => days.flatMap(weekday => ranges.map(([start, end]) => ({ weekday, start, end })));
const all = sido => ({ sido, sigungu: '*' });
const SIDO = ['SEOUL', 'BUSAN', 'DAEGU', 'INCHEON', 'GWANGJU', 'DAEJEON', 'ULSAN', 'SEJONG', 'GYEONGGI', 'GANGWON', 'CHUNGBUK', 'CHUNGNAM', 'JEONBUK', 'JEONNAM', 'GYEONGBUK', 'GYEONGNAM', 'JEJU'];
// 결정 021: 이름·직업·소개·약력·대표 강의·출강 사례·세부 분야는 moimyeon-speaker-app 의 가상 강사 12명(public/lecturers.mjs)을 그대로 옮겼다.
// speaker-app 분야는 가장 가까운 분야 코드로(리더십→LEADERSHIP, 디지털·AI→DIGITAL_IT, 소통→COMMUNICATION_CS, 문화·인문→HUMANITIES, 나머지는 결정 021 J의 새 코드),
// 지역은 서울·경기·인천은 시/도 전체, "전국 협의"는 17개 시/도 전체로 옮겼다. 가능 시간·외부 일정은 8b 데모 값을 그대로 둔다.
const NATIONWIDE = SIDO.map(all);
const speaker = (key, name, job, fields, specialties, base, regions, fee, lecture, intro, career, history, schedule) =>
  ({ key, name, job, fields, specialties, base, regions, fee, topics: lecture, intro, career, history, ...schedule });
const INSTRUCTORS = [
  speaker('inst01', '서지안', '기업교육 강사', ['LEADERSHIP'], [['LEADERSHIP', '리더십'], ['LEADERSHIP', '피드백']], ['SEOUL', '마포구'], [all('SEOUL'), all('GYEONGGI')],
    ['PER_LECTURE', 500000], '신임 팀장 피드백 실습', '팀장이 바로 활용할 수 있는 피드백과 1:1 면담을 실습합니다.', '조직개발 컨설팅 및 팀장 교육 9년', 'IT 기업 리더 온보딩 · 사내 멘토 교육',
    { rules: rules(WEEKDAYS, ['09:00', '18:00']), blocks: [['EXTERNAL_LECTURE', 2, '13:00', '16:00', '다른 기관 강의'], ['PERSONAL', 4, '09:00', '18:00', '개인 일정']] }),
  speaker('inst02', '김도현', 'IT 실무 전문가', ['DIGITAL_IT'], [['DIGITAL_IT', '생성형 AI'], ['DIGITAL_IT', '업무 자동화']], ['SEOUL', '영등포구'], [all('SEOUL'), all('INCHEON')],
    ['HOURLY', 150000], '생성형 AI로 문서 업무 줄이기', '직무별 사례로 생성형 AI를 익히고 반복 업무에 적용합니다.', '업무 자동화 프로젝트 및 기업 교육 7년', '공공기관 AI 실무 교육 · 영업팀 자동화 워크숍',
    { rules: rules([2, 4], ['13:00', '21:00']), blocks: [['EXTERNAL_LECTURE', 8, '14:00', '17:00', '외부 강의']] }),
  speaker('inst03', '박은서', '진로교육 강사', ['CAREER_EDUCATION'], [['CAREER_EDUCATION', '진로 탐색'], ['CAREER_EDUCATION', '청소년 교육']], ['GYEONGGI', '고양시'], [all('GYEONGGI'), all('INCHEON')],
    ['NEGOTIABLE', null], '나의 강점을 직업으로 연결하기', '학생이 관심사와 강점을 발견하고 구체적인 진로 계획을 세우도록 돕습니다.', '중·고교 진로 프로그램 기획 및 강의 8년', '중학교 진로의 날 · 고교 진학 캠프',
    { rules: rules([1, 3, 5], ['08:00', '17:00']), blocks: [['EXTERNAL_LECTURE', 0, '13:00', '15:00', '학교 출강']] }),
  speaker('inst04', '이민재', '스피치 코치', ['COMMUNICATION_CS'], [['COMMUNICATION_CS', '스피치'], ['COMMUNICATION_CS', '프레젠테이션']], ['SEOUL', '종로구'], NATIONWIDE,
    ['PER_LECTURE', 400000], '설득력 있는 3분 발표 만들기', '발표 구조를 설계하고 청중에게 명확하게 전달하는 방법을 연습합니다.', '프레젠테이션 코칭 및 행사 진행 10년', '창업팀 발표 코칭 · 대학 발표 특강',
    { rules: rules(WEEKDAYS, ['10:00', '16:00']), blocks: [] }),
  speaker('inst05', '한소윤', '조직문화 컨설턴트', ['LEADERSHIP'], [['LEADERSHIP', '조직문화'], ['LEADERSHIP', '팀빌딩']], ['GYEONGGI', '성남시'], NATIONWIDE,
    ['HOURLY', 200000], '팀의 일하는 방식 다시 설계하기', '팀이 협업 과정의 문제를 발견하고 실행할 변화를 합의하도록 진행합니다.', '조직문화 진단 및 워크숍 진행 11년', '제조사 협업 워크숍 · 스타트업 팀빌딩',
    { rules: rules([1, 2, 3, 4], ['09:00', '12:00'], ['14:00', '18:00']), blocks: [['PERSONAL', 1, '14:00', '18:00', '']] }),
  speaker('inst06', '정하람', '디지털 교육 강사', ['DIGITAL_IT'], [['DIGITAL_IT', '미디어 리터러시'], ['DIGITAL_IT', '정보 검증']], ['SEOUL', '서대문구'], [all('SEOUL'), all('GYEONGGI')],
    ['NEGOTIABLE', null], '가짜 뉴스와 출처 검증', '학교와 공공기관을 대상으로 정보의 신뢰도를 점검하는 방법을 다룹니다.', '디지털 시민교육 교안 개발 및 강의 6년', '도서관 미디어 특강 · 교원 디지털 연수',
    { rules: [...rules(WEEKDAYS, ['18:00', '21:00']), ...rules([6], ['10:00', '17:00'])], blocks: [] }),
  speaker('inst07', '오유진', '재무 교육 강사', ['ECONOMY_FINANCE'], [['ECONOMY_FINANCE', '재무설계'], ['ECONOMY_FINANCE', '금융 기초']], ['SEOUL', '중구'], [all('SEOUL'), all('GYEONGGI')],
    ['PER_LECTURE', 300000], '첫 월급부터 시작하는 재무설계', '월급 관리와 재무 목표 설정을 생활 속 사례로 설명합니다.', '직장인 대상 금융교육 8년', '신입사원 금융 특강 · 청년센터 교육',
    { rules: rules([3, 4, 5], ['10:00', '17:00']), blocks: [] }),
  speaker('inst08', '윤서현', '심리교육 강사', ['HEALTH_PSYCHOLOGY'], [['HEALTH_PSYCHOLOGY', '스트레스 관리'], ['HEALTH_PSYCHOLOGY', '정신건강']], ['SEOUL', '강남구'], NATIONWIDE,
    ['PER_LECTURE', 350000], '업무 스트레스 신호 알아차리기', '일터에서 스트레스를 알아차리고 대응하는 방법을 다룹니다.', '상담 기반 스트레스 교육 9년', '공공기관 마음건강 교육 · 교직원 연수',
    { rules: rules(WEEKDAYS, ['09:00', '18:00']), blocks: [['EXTERNAL_LECTURE', 9, '09:00', '12:00', '정기 출강']] }),
  speaker('inst09', '최은재', '문화예술 강사', ['HUMANITIES'], [['HUMANITIES', '미술'], ['HUMANITIES', '역사']], ['GYEONGGI', '수원시'], [all('GYEONGGI'), all('INCHEON')],
    ['HOURLY', 180000], '작품으로 읽는 도시의 역사', '미술 작품을 통해 오늘의 도시와 일상을 새롭게 읽습니다.', '전시 해설 및 문화교육 7년', '시립도서관 인문학 강좌 · 시민 예술학교',
    { rules: rules([3, 4, 5], ['13:00', '18:00']), blocks: [] }),
  speaker('inst10', '배지호', '마케팅 실무 전문가', ['MARKETING_BRANDING'], [['MARKETING_BRANDING', '마케팅'], ['MARKETING_BRANDING', '퍼스널브랜딩']], ['GYEONGGI', '화성시'], [all('GYEONGGI'), all('SEOUL')],
    ['PER_LECTURE', 450000], '고객의 언어로 브랜드 소개하기', '작은 팀도 적용할 수 있는 브랜드 메시지 설계를 실습합니다.', '브랜드 전략 및 콘텐츠 마케팅 10년', '소상공인 브랜드 교육 · 대학 창업 특강',
    { rules: rules(WEEKDAYS, ['08:00', '17:00']), blocks: [['PERSONAL', 3, '08:00', '12:00', '']] }),
  speaker('inst11', '신혜림', '진로교육 강사', ['CAREER_EDUCATION'], [['CAREER_EDUCATION', '면접'], ['CAREER_EDUCATION', '취업 준비']], ['SEOUL', '관악구'], [all('SEOUL'), all('INCHEON')],
    ['PER_LECTURE', 600000], '경험을 면접 답변으로 바꾸기', '채용 담당자의 관점에서 이력서와 면접 답변을 다듬습니다.', '채용 실무 및 경력 전환 코칭 8년', '대학 취업캠프 · 청년 이직 워크숍',
    { rules: rules([1, 2, 3, 4, 5, 6], ['09:00', '18:00']), blocks: [] }),
  speaker('inst12', '임태훈', 'IT 실무 전문가', ['DIGITAL_IT'], [['DIGITAL_IT', '데이터 분석'], ['DIGITAL_IT', '정보 검증']], ['SEOUL', '성동구'], NATIONWIDE,
    ['NEGOTIABLE', null], '현업 데이터를 읽는 첫걸음', '현업에서 지표를 정의하고 데이터로 의사결정하는 방법을 설명합니다.', '데이터 분석 및 직무 교육 9년', '기업 데이터 리터러시 교육 · 공공 실무 연수',
    { rules: rules([1, 3], ['10:00', '15:00']), blocks: [] }),
];
const CLIENTS = [
  { key: 'org01', name: '울산 바다제조 인사팀' },
  { key: 'org02', name: '서울 한빛구청 총무과' },
  { key: 'org03', name: '부산 온누리병원 교육팀' },
  { key: 'org04', name: '경기 새솔초등학교' },
  { key: 'org05', name: '대전 과학기업협회' },
];
// 섭외 요청: [섭외자, 강사, 강의 장소 시/도, 시/군/구, 희망 일정(MON 기준 날짜 차이, 시작, 종료), 이후 처리]
// 희망 일정은 하나씩(결정 021 D). 같은 섭외자가 같은 강사에게 대기 요청을 두 건 둘 수는 없다(결정 005 D5).
const REQUESTS = [
  ['org02', 'inst01', 'SEOUL', '마포구', [[0, '10:00', '12:00']], 'accept'],          // 확정 → 연락처 공개
  ['org04', 'inst01', 'GYEONGGI', '수원시', [[0, '10:30', '12:30']], 'closed'],       // 위 수락으로 자동 마감
  ['org01', 'inst03', 'INCHEON', '남동구', [[2, '09:00', '11:00']], null],            // 응답 대기
  ['org04', 'inst08', 'GYEONGGI', '수원시', [[3, '13:00', '15:00']], 'decline'],      // 거절(주제 안 맞음)
  ['org05', 'inst04', 'DAEJEON', '유성구', [[1, '10:00', '12:00']], 'cancel'],        // 섭외자 취소
  ['org02', 'inst02', 'SEOUL', '마포구', [[1, '14:00', '16:00']], null],              // 응답 대기
  ['org02', 'inst08', 'SEOUL', '마포구', [[7, '14:00', '16:00']], 'accept'],          // 확정
  ['org03', 'inst06', 'GYEONGGI', '성남시', [[5, '10:00', '13:00']], null],           // 토요일 강의 대기
  ['org01', 'inst10', 'GYEONGGI', '화성시', [[10, '13:00', '15:00']], 'accept'],      // 확정
];
const EXPECTED = { ACCEPTED: 3, CANCELLED_BY_CLIENT: 1, CLOSED_BY_CONFLICT: 1, DECLINED: 1, PENDING: 3 };

// ---------- 나머지 강사(합계 1,000명 맞추기): 정해진 씨앗으로 만든 무작위 값이라 다시 만들어도 같다 ----------
// 분야별 세부 분야 후보와 직업·활동 후보(결정 021 H·L). speaker-app 의 값에 법정 의무교육 분야 값을 더했다.
const SPECIALTIES = {
  HARASSMENT_PREVENTION: ['성인지 감수성', '피해자 지원'], DISABILITY_AWARENESS: ['장애 이해', '통합 고용'], PRIVACY: ['개인정보 처리', '정보 보안'],
  INDUSTRIAL_SAFETY: ['중대재해 예방', '현장 안전'], WORKPLACE_BULLYING: ['조직 갈등', '신고 절차'], LEADERSHIP: ['리더십', '피드백', '조직문화', '팀빌딩'],
  COMMUNICATION_CS: ['스피치', '프레젠테이션', '고객 응대'], DIGITAL_IT: ['생성형 AI', '업무 자동화', '데이터 분석', '미디어 리터러시', '정보 검증'],
  HUMANITIES: ['미술', '역사', '고전 읽기'], CAREER_EDUCATION: ['진로 탐색', '청소년 교육', '면접', '취업 준비'], ECONOMY_FINANCE: ['재무설계', '금융 기초'],
  HEALTH_PSYCHOLOGY: ['스트레스 관리', '정신건강'], MARKETING_BRANDING: ['마케팅', '퍼스널브랜딩'],
};
const FIELDS = Object.keys(SPECIALTIES);
const JOBS = ['기업교육 강사', 'IT 실무 전문가', '진로교육 강사', '스피치 코치', '조직문화 컨설턴트', '디지털 교육 강사', '재무 교육 강사', '심리교육 강사',
  '문화예술 강사', '마케팅 실무 전문가', '법정의무교육 강사', '안전보건 강사'];
const SURNAMES = ['김', '이', '박', '최', '정', '강', '조', '윤', '장', '임', '한', '오', '서', '신', '권', '황'];
const GIVEN = ['민준', '서윤', '도현', '하은', '지호', '수아', '예준', '지유', '시우', '채원', '주원', '다인', '건우', '소율', '현서', '유나'];
let seed = 20261216;
const rand = n => { seed = (seed * 1103515245 + 12345) % 2147483648; return Math.floor(seed / 65536) % n; };
const pick = list => list[rand(list.length)];
const hhmm = minutes => `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`;
function bulkInstructor(i) {
  const fields = [...new Set(Array.from({ length: 1 + rand(3) }, () => pick(FIELDS)))];
  const regions = [...new Set(Array.from({ length: 1 + rand(3) }, () => pick(SIDO)))].map(all);
  const days = [...new Set(Array.from({ length: 2 + rand(4) }, () => 1 + rand(7)))].sort();
  const start = (8 + rand(5)) * 60, end = Math.min(start + (4 + rand(6)) * 60, 22 * 60);
  const blocks = Array.from({ length: rand(5) }, () => {
    const from = (8 + rand(9)) * 60 + 30 * rand(2);
    return [rand(2) ? 'EXTERNAL_LECTURE' : 'PERSONAL', rand(60), hhmm(from), hhmm(Math.min(from + (1 + rand(4)) * 60, 23 * 60)), ''];
  });
  const specialties = [...new Map(fields.map(f => { const tag = pick(SPECIALTIES[f]); return [f + tag, [f, tag]]; })).values()];
  const name = pick(SURNAMES) + pick(GIVEN);
  return { key: `bulk${String(i).padStart(4, '0')}`, name, job: pick(JOBS), fields, specialties, base: [regions[0].sido, null], regions,
    fee: rand(3) === 0 ? ['NEGOTIABLE', null] : ['PER_LECTURE', 200000 + 50000 * rand(8)], topics: `${specialties[0][1]} 기관 맞춤 교육`,
    intro: `${name} 강사입니다. 기관 상황에 맞춰 사례 중심으로 진행합니다.`, career: '공공기관·기업 출강 경력 (데모 데이터)', history: null,
    rules: rules(days, [hhmm(start), hhmm(end)]), blocks };
}

const email = key => `${key}@${DOMAIN}`;
const phone = n => `010-9${String(Math.floor(n / 10000)).padStart(3, '0')}-${String(n % 10000).padStart(4, '0')}`;

if (!args.apply && !args.measure) {
  console.log(`로컬 moimyeon DB에 데모 데이터를 넣습니다 (기준 월요일 ${MON}).
- 강사 ${INSTRUCTORS.length + BULK}명: 이름 붙은 강사 ${INSTRUCTORS.length}명(inst01~inst12) + 무작위 강사 ${BULK}명(bulk0001~). 프로필·출강 지역·요일별 가능 시간·외부/개인 일정
- 섭외자 ${CLIENTS.length}명(org01~org05), 섭외 요청 ${REQUESTS.length}건: 확정 3, 자동 마감 1, 거절 1, 섭외자 취소 1, 응답 대기 3 (실제 API로 만듦)
- 계정 이메일은 <키>@${DOMAIN}, 비밀번호는 README의 데모 비밀번호
실행: node db/seed-demo.mjs --apply   |   검색 시간 재기: node db/seed-demo.mjs --measure`);
  process.exit(0);
}

// ---------- HTTP: 세션 쿠키와 CSRF를 들고 다니는 작은 클라이언트 ----------
class Session {
  cookie = '';
  async call(method, path, body, form = false) {
    const headers = { Accept: 'application/json' };
    if (method !== 'GET') {
      const csrf = await this.call('GET', '/api/auth/csrf');
      headers[csrf.header] = csrf.token;
    }
    if (this.cookie) headers.Cookie = this.cookie;
    if (body !== undefined) headers['Content-Type'] = form ? 'application/x-www-form-urlencoded' : 'application/json';
    const res = await fetch(API + path, { method, headers, body: body === undefined ? undefined : form ? new URLSearchParams(body) : JSON.stringify(body) });
    for (const c of res.headers.getSetCookie()) if (c.startsWith('JSESSIONID=')) this.cookie = c.split(';')[0];
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text.slice(0, 300)}`);
    return text ? JSON.parse(text) : null;
  }
  static async login(key) {
    const s = new Session();
    await s.call('POST', '/api/auth/login', { email: email(key), password: DEMO_PASSWORD }, true);
    return s;
  }
}

async function apply(db) {
  const [[lock]] = await db.query("SELECT GET_LOCK('moimyeon:demo-booking:v1', 8) AS acquired");
  if (lock.acquired !== 1) throw new Error('다른 데모 데이터 작업이 끝난 뒤 다시 실행하세요.');
  const total = INSTRUCTORS.length + BULK + CLIENTS.length;
  const [[{ n: existing }]] = await db.execute('SELECT COUNT(*) AS n FROM users WHERE email LIKE ?', ['%@' + DOMAIN]);
  if (existing && existing !== total) throw new Error(`데모 계정이 ${existing}개 있습니다(기대 ${total}). --bulk 값을 처음과 같게 주세요.`);
  const ids = new Map();
  if (existing) {
    console.log(`데모 계정 ${existing}개가 이미 있어 계정·강사 데이터는 건너뜁니다.`);
    const [rows] = await db.execute('SELECT id, email FROM users WHERE email LIKE ?', ['%@' + DOMAIN]);
    for (const r of rows) ids.set(r.email.split('@')[0], r.id);
  } else {
    const started = performance.now();
    const people = [...INSTRUCTORS, ...Array.from({ length: BULK }, (_, i) => bulkInstructor(i + 1))];
    await db.beginTransaction();
    try {
      let n = 0;
      for (const c of CLIENTS) {
        const [r] = await db.execute('INSERT INTO users(email,password_hash,name,phone,role) VALUES (?,?,?,?,?)', [email(c.key), DEMO_HASH, c.name.split(' ')[1] + ' 담당자', phone(++n), 'USER']);
        ids.set(c.key, r.insertId);
      }
      for (const p of people) {
        // 강사 프로필을 저장하면 서비스가 역할을 HOST 로 바꾼다(InstructorProfiles). 같은 결과를 바로 넣는다.
        const [r] = await db.execute('INSERT INTO users(email,password_hash,name,phone,role) VALUES (?,?,?,?,?)', [email(p.key), DEMO_HASH, p.name, phone(++n), 'HOST']);
        const id = r.insertId; ids.set(p.key, id);
        await db.execute(`INSERT INTO instructor_profiles(user_id,intro,main_topics,career_summary,base_sido,base_sigungu,fee_type,fee_amount,contact_phone,contact_email,job_title,lecture_history)
          VALUES (?,?,?,?,?,?,?,?,?,?,?,?)`, [id, p.intro, p.topics, p.career, p.base[0], p.base[1], p.fee[0], p.fee[1], phone(n), email(p.key), p.job, p.history]);
        await db.query('INSERT INTO instructor_fields(user_id,field_code) VALUES ?', [p.fields.map(f => [id, f])]);
        if (p.specialties.length) await db.query('INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES ?', [p.specialties.map(([f, tag]) => [id, f, tag])]);
        await db.query('INSERT INTO instructor_regions(user_id,sido,sigungu) VALUES ?', [p.regions.map(r => [id, r.sido, r.sigungu])]);
        await db.query('INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES ?', [p.rules.map(r => [id, r.weekday, r.start, r.end])]);
        if (p.blocks.length) await db.query('INSERT INTO schedule_blocks(user_id,kind,starts_at,ends_at,memo) VALUES ?',
          [p.blocks.map(([kind, d, s, e, memo]) => [id, kind, dbAt(plus(MON, d), s), dbAt(plus(MON, d), e), memo || null])]);
      }
      await db.commit();
    } catch (e) { await db.rollback(); throw e; }
    console.log(`계정·강사 데이터: 강사 ${people.length}명, 섭외자 ${CLIENTS.length}명 (${Math.round(performance.now() - started)} ms, 한 트랜잭션)`);
  }

  // 섭외 요청은 실제 API로. 이미 데모 요청이 있으면 다시 만들지 않는다.
  const clientIds = CLIENTS.map(c => ids.get(c.key));
  const [[{ n: made }]] = await db.query('SELECT COUNT(*) AS n FROM booking_requests WHERE client_id IN (?)', [clientIds]);
  if (made) {
    console.log(`데모 섭외 요청 ${made}건이 이미 있어 건너뜁니다.`);
    return;
  }
  const sessions = new Map();
  const as = async key => sessions.get(key) ?? sessions.set(key, await Session.login(key)).get(key);
  const created = [];
  for (const [org, inst, sido, sigungu, slots, after] of REQUESTS) {
    const c = CLIENTS.find(x => x.key === org);
    const body = { instructorId: ids.get(inst), orgName: c.name, contactName: '교육 담당자', contactPhone: '010-2000-3000',
      topic: INSTRUCTORS.find(x => x.key === inst).topics, requestNote: '데모 요청입니다.',
      audience: '전 직원', expectedHeadcount: 40, sido, sigungu, addressDetail: '본관 대강당', budget: 400000,
      slots: slots.map(([d, s, e]) => ({ startsAt: at(plus(MON, d), s), endsAt: at(plus(MON, d), e) })) };
    const r = await (await as(org)).call('POST', '/api/booking-requests', body);
    created.push({ id: r.id, org, inst, after, slotId: r.slots[0].id });
  }
  // 수락(같은 시간의 다른 요청은 서비스가 자동 마감) → 거절 → 섭외자 취소
  for (const r of created.filter(x => x.after === 'accept'))
    await (await as(r.inst)).call('POST', `/api/me/received-requests/${r.id}/accept`, { slotId: r.slotId });
  for (const r of created.filter(x => x.after === 'decline'))
    await (await as(r.inst)).call('POST', `/api/me/received-requests/${r.id}/decline`, { reason: 'TOPIC_MISMATCH', note: '요청하신 대상(초등 교직원)에 맞는 사례가 부족합니다.' });
  for (const r of created.filter(x => x.after === 'cancel'))
    await (await as(r.org)).call('POST', `/api/me/booking-requests/${r.id}/cancel`, {});
  const [states] = await db.query('SELECT status, COUNT(*) AS n FROM booking_requests WHERE client_id IN (?) GROUP BY status ORDER BY status', [clientIds]);
  console.log('데모 섭외 요청:', states.map(s => `${s.status} ${s.n}`).join(', '));
  for (const [k, v] of Object.entries(EXPECTED))
    if (Number(states.find(s => s.status === k)?.n ?? 0) !== v) throw new Error(`요청 상태 ${k} 가 ${v}건이 아닙니다.`);
}

// ---------- HTTP 검색 응답 시간: 4b 부하 테스트와 비슷한 검색 6가지(마지막만 데모 데이터에 맞춰 늦은 시간대), 5회 예열 뒤 30회 (응답 본문을 다 읽을 때까지) ----------
async function measure(db) {
  const [[{ n }]] = await db.query('SELECT COUNT(*) AS n FROM instructor_profiles');
  const wed = plus(MON, 2);
  const cases = [
    ['조건 없음', {}],
    ['분야+시/도', { field: 'PRIVACY', sido: 'SEOUL' }],
    ['날짜만', { date: wed }],
    ['날짜+시간대', { date: wed, start: '10:00', end: '12:00' }],
    ['분야+시/도+날짜+시간대', { field: 'LEADERSHIP', sido: 'GYEONGGI', date: wed, start: '14:00', end: '16:00' }],
    ['날짜+늦은 시간대(18:00~20:00)', { date: wed, start: '18:00', end: '20:00' }],
    // 결정 021 L: 키워드(LIKE)·직업·세부 분야
    ['키워드(리더십)', { q: '리더십' }],
    ['키워드+날짜+시간대', { q: '데이터', date: wed, start: '10:00', end: '12:00' }],
    ['직업+세부 분야', [['jobs', 'IT 실무 전문가'], ['jobs', '기업교육 강사'], ['tags', '생성형 AI']]],
  ];
  const s = new Session();
  console.log(`HTTP 검색 응답 시간: ${API}/api/instructors, 강사 프로필 ${n}명, 기준 날짜 ${wed}, 5회 예열 후 30회`);
  console.log('| 검색 | 첫 페이지 | 중앙값 ms | 최대 ms |\n|---|---|---|---|');
  for (const [label, q] of cases) {
    const path = '/api/instructors?' + new URLSearchParams(q);
    let page;
    for (let i = 0; i < 5; i++) page = await s.call('GET', path);
    const times = [];
    for (let i = 0; i < 30; i++) { const t = performance.now(); page = await s.call('GET', path); times.push(performance.now() - t); }
    times.sort((a, b) => a - b);
    console.log(`| ${label} | ${page.items.length}명 | ${((times[14] + times[15]) / 2).toFixed(1)} | ${times[29].toFixed(1)} |`);
  }
}

const mysql = require('mysql2/promise');
const env = parseEnv(await readFile(new URL('../.env', import.meta.url), 'utf8'));
if (!env.MYSQL_PASSWORD) throw new Error('.env의 MYSQL_PASSWORD가 필요합니다.');
try { await fetch(API + '/api/health'); } catch { throw new Error(`백엔드(${API})에 연결하지 못했습니다. docker compose up 또는 mvn spring-boot:run 으로 켜 주세요.`); }
const db = await mysql.createConnection({ host: '127.0.0.1', port: 3307, database: 'moimyeon', user: 'moimyeon',
  password: env.MYSQL_PASSWORD, charset: 'utf8mb4', connectTimeout: 5000, timezone: '+09:00', dateStrings: true });
try {
  if (args.apply) await apply(db);
  if (args.measure) await measure(db);
} finally { await db.end(); }
