# 모이면 · 일정을 먼저 확인하는 강사 섭외 플랫폼

기관·기업의 교육 담당자(섭외자)가 **강사의 비어 있는 시간을 먼저 보고** 섭외 요청을 보내는 서비스입니다.

> 이 폴더(`moimyeon-dev-speaker`, 브랜치 `feature/speaker-design`)는 `moimyeon-dev-gangsa`의 기능·기술 스택에 `moimyeon-speaker-app`의 화면 디자인을 입힌 통합본입니다([결정 021](docs/decisions/021-speaker-app-디자인-통합.md)). 희망 일정은 하나만 받고, 강사 프로필에 직업·활동·세부 분야·출강 사례가 더해졌습니다.
강사는 요일별 가능 시간과 외부 일정을 등록하고, 받은 요청을 수락하거나 거절합니다. 수락하면 강의가 확정되고, 같은 시간에 겹치는 다른 요청은 자동으로 마감됩니다.

```
섭외자: 키워드·분야·세부 분야·직업·지역·날짜로 강사 찾기 → 강사 대화상자의 달력에서 가능한 시간 하나 고르기 → 섭외 요청
강사:   프로필·출강 지역 → 요일별 가능 시간 → 외부 일정 → 요청함에서 수락/거절
수락:   확정 강의 1건 → 강사 달력에 기록 → 섭외자에게 강사 연락처 공개 → 겹치는 요청은 "자동 마감"
기한:   48시간 안에 응답이 없으면 "만료" → 섭외자에게 "다른 강사 찾기" 안내
```

- 무엇을 만들었는지: [MVP.md](MVP.md) · 구조 검토: [REVIEW.md](REVIEW.md) · 안 한 것과 한계: [미구현과 한계](docs/강사섭외/06-미구현과-한계.md)
- 결정 기록: [docs/decisions](docs/decisions/000-결정-목록.md) · 단계별 결과와 수치: [05-단계별-결과](docs/강사섭외/05-단계별-결과.md)
- 이전 모집형 서비스 문서: [docs/보관/모집형](docs/보관/모집형/README.md)

## 한 번에 실행하기 (Docker)

Docker Desktop만 있으면 됩니다.

1. 루트의 `.env.example`을 `.env`로 복사하고 `MYSQL_PASSWORD`, `MYSQL_ROOT_PASSWORD`를 정합니다. (이미 `.env`가 있으면 그대로 씁니다.)
2. 루트에서 실행합니다.
   ```bash
   docker compose up -d --build
   ```
3. 화면: http://localhost:8000 · API 문서: http://localhost:8080/swagger-ui.html
4. 멈추기: `docker compose stop` (데이터는 볼륨에 남습니다. `down -v`는 데이터까지 지우니 쓰지 마세요.)

| 서비스 | 주소 | 설명 |
|---|---|---|
| frontend | 127.0.0.1:8000 | Vite로 빌드한 화면을 nginx가 내보내고 `/api`는 backend로 넘깁니다 |
| backend | 127.0.0.1:8080 | Spring Boot (Java 21). 이미지 빌드 때 테스트는 돌리지 않습니다(아래 "테스트") |
| mysql | 127.0.0.1:3307 | 공식 이미지 `mysql:8.4`(8.4 LTS). **새 볼륨일 때만** `db/schema.sql`을 적용합니다 |

> **볼륨**: MySQL 초기화 스크립트는 새 볼륨에서만 실행됩니다. 이 폴더는 볼륨 `moimyeon-dev-speaker_mysql_schema_data`를 씁니다(결정 022). 예전 스키마로 만든 볼륨에는 표가 맞지 않으니, 새 볼륨으로 띄운 뒤 데모 데이터를 다시 넣으세요.
> 같은 포트(3307·8080·8000)를 쓰는 다른 모이면 폴더의 컨테이너가 켜져 있으면 먼저 멈춰 주세요.

## DB (MySQL Workbench로 보기)

| 항목 | 값 |
|---|---|
| DBMS | MySQL 8.4 (Docker 공식 이미지 `mysql:8.4`, 확인한 버전 8.4.13), InnoDB |
| 문자 집합 | `utf8mb4` / `utf8mb4_0900_ai_ci`, 시간대 Asia/Seoul (`time_zone='+09:00'`) |
| 스키마 파일 | [`db/schema.sql`](db/schema.sql) 하나, 표 11개 |
| Workbench 연결 | Hostname `127.0.0.1`, Port `3307`, Username `moimyeon`, Password는 `.env`의 `MYSQL_PASSWORD`, Default Schema `moimyeon` |
| ERD 그리기 | Workbench → Database → Reverse Engineer… → 위 연결 → `moimyeon` 선택 |

| 표 | 내용 |
|---|---|
| `users` | 계정. 역할 `USER`(섭외자)·`HOST`(강사 프로필 저장 후)·`ADMIN`(가입으로는 생기지 않음) |
| `instructor_profiles` | 강사 프로필(users 1:1): 직업·활동, 대표 강의, 소개, 약력, 출강 사례, 활동 지역, 강의료, 연락처 |
| `instructor_fields` | 강사의 강의 분야(복수) |
| `instructor_specialties` | 분야별 세부 분야 태그 |
| `instructor_regions` | 출강 가능 지역(시/도 전체 또는 시/군/구) |
| `availability_rules` | 요일별 반복 가능 시간 |
| `schedule_blocks` | 외부 강의·개인 일정(막힌 시간) |
| `booking_requests` | 섭외 요청(응답 기한, 상태, 거절 사유) |
| `booking_request_slots` | 요청의 희망 일정(지금은 요청당 1개) |
| `bookings` | 확정 강의(같은 강사 같은 시작 시각 중복 불가) |
| `booking_status_history` | 요청·희망 일정·확정 강의의 상태 변경 이력 |

예전 모집형 서비스 표(courses, ranked_*, payments 등 22개)와 마이그레이션 01~08은 [docs/보관/db](docs/보관/db)에 있습니다. 지금 서비스는 쓰지 않습니다(결정 022).

## 데모 데이터

강사 1,000명(이름 붙은 강사 12명 + 무작위 988명), 섭외자 5명, 섭외 요청 9건(확정 3 · 자동 마감 1 · 거절 1 · 취소 1 · 응답 대기 3)을 넣습니다.
계정·강사 일정은 SQL로 한 번에 넣고, 섭외 요청과 수락·거절·취소는 실제 API를 불러 만듭니다. 날짜는 실행한 날 기준(7일 뒤 이후 첫 월요일부터)입니다.

```bash
cd e2e && npm ci && cd ..          # 처음 한 번 (mysql2 를 빌려 씀)
node db/seed-demo.mjs              # 무엇을 넣는지 보기
node db/seed-demo.mjs --apply      # 넣기 (DB와 백엔드가 켜져 있어야 함, 다시 실행하면 건너뜀)
node db/seed-demo.mjs --measure    # 강사 1,000명에서 HTTP 검색 응답 시간 재기
```

- 로그인: 강사 `inst01`~`inst12`, 섭외자 `org01`~`org05` 뒤에 `@booking.demo.moimyeon.invalid`. 비밀번호는 모두 `Moimyeon-demo-26!`(시연 전용).
- 둘러보기 예: `org02`로 로그인 → "보낸 요청"에서 확정 강의와 강사 연락처 확인. `inst01`로 로그인 → "강사 공간"에서 달력과 요청함(자동 마감된 요청은 지난 요청 탭) 확인.
- 만료·완료 상태는 시간이 지나야 생겨서 데모 데이터에는 없습니다. Visual E2E(B05)가 시계를 옮겨 확인합니다.

## 개발 모드로 실행하기

Java 21, Maven, Node.js 24가 필요합니다.

1. DB만 띄우기: `docker compose up -d mysql`
2. 백엔드: `backend`에서 환경 변수 `MOIMYEON_DB_PASSWORD`에 `.env`의 `MYSQL_PASSWORD` 값을 넣고 `mvn spring-boot:run` (PowerShell: `$env:MOIMYEON_DB_PASSWORD = '값'`)
3. 프런트: `frontend`에서 `npm install` → `npm run dev` → http://localhost:5173 (`/api`는 8080으로 넘어갑니다)

섭외 정책 값(응답 기한 48시간, 희망 일정 1개(결정 021), 이동 여유 30분, 최소 3일 전 요청, 90일까지 공개, 만료 확인 30초 간격 등)은 `backend/src/main/resources/application.properties`의 `moimyeon.booking.*`에 있습니다.

## 테스트

| 무엇 | 명령 (폴더) | 마지막 결과 (2026-12-16) |
|---|---|---|
| 백엔드 단위 + 시나리오 (H2) | `mvn test` (`backend`) | 90건 통과 |
| 백엔드 + MySQL 통합·동시성·부하 (Testcontainers, Docker 필요) | `mvn -B -Pbooking-mysql-it verify` (`backend`) | 단위 90 + IT 80건 통과 |
| 프런트 계산 함수 | `npm test` (`frontend`) | 24건 통과 |
| 프런트 타입 검사·빌드 | `npm run build` (`frontend`) | 통과 |
| Visual E2E (실제 브라우저, 전용 DB) | `e2e` 폴더: `npm ci` → `npm run e2e:init`(처음 한 번) → `npm run e2e:up` → `node run.mjs --scenario=ALL` → `npm run e2e:down` | 11/11 통과 (계정 5 + 섭외 6) |
| E2E DB 전체 불변식 (이중 확정 0 등) | `npm run e2e:metrics` (`e2e`) | 위반 0 |

- MySQL 테스트는 Docker가 없으면 실패합니다(건너뛰지 않습니다).
- Visual E2E는 따로 띄우는 E2E 전용 DB(3308)·백엔드(18080)·화면(15173)을 씁니다. 개발 DB는 건드리지 않습니다. `--headless`를 붙이면 창 없이, 빼면 화면을 보면서 실행합니다. 시나리오 목록: `npm run e2e:list`.
- 동시 수락 방식 비교, 강사 1,000명 검색, 스케줄러 처리 시간 같은 수치와 그 출처는 [05-단계별-결과의 8a·8b](docs/강사섭외/05-단계별-결과.md)에 있습니다.

## 폴더

| 폴더 | 내용 |
|---|---|
| `backend` | Spring Boot API. 섭외 핵심: `InstructorProfiles`·`InstructorSchedules`(강사·일정), `InstructorSearch`(찾기), `BookingRequests`(요청), `BookingResponses`(수락·거절), `BookingSweeper`(만료·완료), `InstructorLock`(강사 행 잠금) |
| `frontend` | React + TypeScript. `Host.tsx`(강사 공간), `Client.tsx`(강사 찾기·요청) |
| `db` | MySQL 스키마(`schema.sql`), 데모 시드(`seed-demo.mjs`) |
| `e2e` | Visual E2E (Playwright), 불변식 검사 스크립트 |
| `docs` | 결정 기록, 단계별 결과, 보관 문서 |
