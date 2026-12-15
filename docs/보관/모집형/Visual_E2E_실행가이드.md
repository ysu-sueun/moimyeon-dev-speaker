# Visual E2E 실행 가이드

실제 서버(Spring Boot), 실제 MySQL 8.4, 실제 Node 모의 PG, 실제 Chrome 창으로 모이면의 정상 흐름·오류·경계값을 **눈으로 보면서** 검증합니다.
각 시나리오는 **브라우저 화면(UI) · 백엔드 API · MySQL 저장값**이 모두 기대와 일치할 때만 PASS입니다. HTTP 200이나 성공 문구만으로는 통과하지 않습니다.

> **dev-7 적용판 (2026-12-07, dev-5에서 이식)**
> - Compose 프로젝트 이름이 `moimyeon-e2e-7`입니다(볼륨 `moimyeon-e2e-7_mysql_e2e_data`). dev-5의 테스트 DB와 데이터가 섞이지 않습니다.
> - 포트(3308·19091·18080·15173)는 dev-5와 같습니다. **dev-5와 dev-7 테스트 환경을 동시에 켤 수 없습니다.** 바꿀 때는 켜져 있는 쪽에서 `npm run e2e:down` 후 다른 쪽에서 `npm run e2e:up`.
> - 화면 조작(`e2e/lib/ui.mjs`)은 새 디자인을 따릅니다: 강사 등록 5단계(기본 정보 → 사진·소개 → 커리큘럼 → 일정·모집 → 검토, 미리보기 후 등록), 수강생 신청 3단계(일정 선택 → 지망·동의 → 결제 확인), 상세 페이지의 상태 배지·수업 장소 영역.
> - `db/06_decision_notes.sql`을 dev-5에서 가져와 앱 `compose.yaml`에도 등록했습니다(누락 보완).
> - 맥에서 실행하려고 `frontend/node_modules`를 새로 설치했습니다. 원래 있던 윈도우용 폴더는 `frontend/node_modules.win`으로 보관되어 있습니다.

---

## 1. 무엇이 분리되어 있나 (기존 환경 보호)

| 구분 | 개발용(기존) | Visual E2E 전용 |
|---|---|---|
| Docker Compose 프로젝트 | `moimyeon-mvp` | `moimyeon-e2e-7` (`e2e/compose.e2e.yaml`) |
| MySQL | 3307 / `moimyeon` | **127.0.0.1:3308 / `moimyeon_e2e`** (볼륨 `mysql_e2e_data`) |
| 모의 PG | 9091 / `mock-pg/data/payments.json` | **127.0.0.1:19091 / `e2e/.data/mock-pg/payments.json`** |
| 백엔드 | 8080 | **127.0.0.1:18080**, 프로필 `visual-e2e` |
| 프론트엔드 | 5173 | **127.0.0.1:15173** (`frontend/vite.e2e.config.ts`) |
| 비밀값 | `.env` | `e2e/.env.e2e` (자동 생성, git 제외, 권한 600) |

- 기존 `moimyeon` 스키마와 기존 PG 장부는 **읽지도 쓰지도 않습니다.**
- 테스트 데이터는 사용자가 `npm run e2e:reset`을 실행하기 전까지 **그대로 남습니다.** (실행마다 계정·클래스 이름에 실행 ID가 붙어 서로 겹치지 않습니다.)
- `docker compose down -v`는 사용하지 않습니다. `e2e:down`은 컨테이너를 **멈추기만** 하고 데이터는 유지합니다.

### 백엔드에 추가된 것 (비즈니스 로직 변경 없음)

| 파일 | 역할 |
|---|---|
| `backend/src/main/java/kr/moimyeon/api/VisualE2eConfig.java` | 가상 시계(`MutableClock`, `@Primary`)와 `/api/dev-e2e/**` 전용 보안 체인 |
| `backend/src/main/java/kr/moimyeon/api/VisualE2eController.java` | 시계·스케줄러·PG 워커·초기화 제어 API |
| `backend/src/main/resources/application-visual-e2e.properties` | E2E 포트·DB·모의 PG 주소, 백그라운드 워커를 하루 간격으로 늦춤 |
| `backend/src/test/java/kr/moimyeon/api/VisualE2eGuardTest.java` | "프로필+플래그 둘 다 켜야만 활성화" 보장 테스트 |

제어 API는 **`visual-e2e` 프로필 AND `MOIMYEON_E2E_CONTROL=true`** 일 때만 빈이 생성됩니다. 켜져도 **루프백(127.0.0.1) + `X-E2E-Token` 헤더(16자 이상, 상수 시간 비교)** 가 없으면 403입니다.
앱의 기존 보안 체인(세션 로그인·CSRF·권한)은 그대로이며, 배정 엔진·잠금 순서·PG 트랜잭션 분리는 손대지 않았습니다.

| 제어 API | 설명 |
|---|---|
| `GET /api/dev-e2e/clock` · `GET /api/dev-e2e/info` | 현재 가상 시각 / 연결된 스키마 |
| `POST /api/dev-e2e/clock/set` `{at, frozen}` | 가상 시각 지정(기본 정지) |
| `POST /api/dev-e2e/clock/advance` `{seconds, minutes, hours}` | 시각 전진(음수 불가) |
| `POST /api/dev-e2e/clock/reset` | 실제 시각으로 복귀 |
| `POST /api/dev-e2e/scheduler/sweep` | 마감 판정·제안 만료·충원 처리 1회 |
| `POST /api/dev-e2e/pg/pump` `{rounds, advanceSeconds}` | 결제·환불 워커 N회 |
| `POST /api/dev-e2e/reset` | `moimyeon_e2e` 스키마일 때만 모든 행 삭제(구조 유지) |

---

## 2. 준비물

- Docker Desktop (실행 중), JDK 21, Maven 3.9+, Node 22+ (24 권장)
- Google Chrome (설치된 Chrome을 사용합니다. 없으면 `--browser=chromium` 후 `npx playwright install chromium`)

---

## 3. 원클릭 실행 — macOS / Linux

```bash
cd e2e
```

```bash
npm ci
```

```bash
npm run e2e:init
```

```bash
npm run e2e:up
```

```bash
npm run e2e:visual -- --scenario=ALL --slow=600
```

끝나면:

```bash
npm run e2e:down
```

## 4. 원클릭 실행 — Windows PowerShell

> 처음 설치부터 결과 확인·문제 해결까지 Windows 기준 단계별 안내는 [Visual_E2E_윈도우_실행방법.md](Visual_E2E_윈도우_실행방법.md)를 보세요. PowerShell에서는 `npm` 대신 `npm.cmd`, 테스트 실행은 `node run.mjs …`를 쓰는 것이 안전합니다.

```powershell
cd e2e
npm ci
npm run e2e:init
npm run e2e:up
npm run e2e:visual -- --scenario=ALL --slow=600
npm run e2e:down
```

- `e2e:init`은 처음 한 번만 필요합니다. 이미 있는 `e2e/.env.e2e` 값은 유지합니다.
- `e2e:up`은 MySQL·모의 PG 컨테이너 → 백엔드(`mvn spring-boot:run`, 프로필 `visual-e2e`) → 프론트엔드(Vite) 순서로 띄우고 준비될 때까지 기다립니다. 로그는 `e2e/.data/logs/`에 남습니다.
- 처음 MySQL이 만들어질 때 `db/01, 02, 04, 05, 06` DDL이 순서대로 적용됩니다.

---

## 5. 실행 옵션

```bash
npm run e2e:visual -- --scenario=PG_ERRORS --step
```

| 옵션 | 의미 |
|---|---|
| `--scenario=` | `ALL`, 묶음(`AUTH`/`G1`, `COURSE`/`G2`, `PG`/`PG_ERRORS`/`G3`, `WORKFLOW`/`G4`, `W`, `F`), 또는 ID 목록 `W03,F03,P05` |
| `--slow=600` | 브라우저 동작마다 600ms 지연(slowMo). 기본 250 |
| `--step` | 단계마다 멈춤. Enter(또는 HUD의 "다음 ▷")로 진행 |
| `--headless` | 창 없이 실행(CI·빠른 확인용) |
| `--keep-open` | 통과한 시나리오 창도 닫지 않음 |
| `--no-pause-on-fail` | 실패해도 멈추지 않고 다음으로 진행(창은 유지) |
| `--methods=POINTS,LEXICOGRAPHIC` | W01–W12를 두 비교 방식으로 각각 실행 |
| `--reset` | 실행 전에 E2E 데이터를 비움(사용자가 명시할 때만) |
| `--list` | 시나리오 목록만 출력 (`npm run e2e:list`) |

**키보드(터미널)**: `p` 또는 스페이스 = 일시정지/재개 · Enter/`n` = 다음 단계 · `s` = 단계 모드 켜기/끄기 · `q` = 현재 시나리오 후 종료 · Ctrl+C = 즉시 종료

**HUD(브라우저 오른쪽 위)**: 시나리오 ID·이름, 현재 단계, 이 창의 역할(강사/수강생1…), 서버 가상 시각, 기대 결과(정상 통과 / 의도된 오류), 최근 확인 8건(✔/✘ 기대·실제), PASS/FAIL 배지, ⏸ 정지 · 다음 ▷ 버튼.
역할마다 별도 브라우저 컨텍스트(쿠키 분리)를 쓰므로 강사 창과 수강생 창이 따로 뜹니다. 브라우저 시계도 서버 가상 시각에 맞춰 둡니다.

---

## 6. 시나리오 구성 (총 42개)

시나리오별 상황·진행 단계·통과 조건은 [Visual_E2E_시나리오_설명.md](Visual_E2E_시나리오_설명.md)에 있습니다.

| 묶음 | ID | 내용 |
|---|---|---|
| G1 인증·권한·보안 | A01–A09 | 가입·로그인·로그아웃, 중복 이메일 409, 형식 오류(화면 검증·API 400), role 주입 무시, USER의 강사 화면·API 403, 타 강사 클래스 404·판정 거부, 자기 클래스 신청 차단, 상세 주소 공개 범위, CSRF 403 |
| G2 클래스 등록 | C01–C05 | 원데이·정규 화면 등록, 비정상 값(후보 0/6개, 최소>정원, 음수 가격, 회차 겹침, 전날 17:01 마감 거부/17:00 허용), 일정 충돌 경고 취소/강행, 카탈로그 검색·탭·요일·가격·날짜·뷰·마감 후보 제외 |
| G3 모의 PG | P01–P11 | APPROVE, DECLINE→새 ID 재결제, SERVER_ERROR, TIMEOUT_BEFORE/AFTER_APPROVAL(이중 청구 없음), REFUND_ERROR, REFUND_TIMEOUT(이중 환불 없음), 같은 ID 내용 변경 409, 진행 중 중복 결제 차단, 구형 apply/pay 차단, 마감 후 승인 보상 환불 |
| G4 핵심 흐름 | W01–W12 | `backend/workflow-scenarios/*.json`을 그대로 읽어 화면 클릭 + 제어 API로 재생 |
| G4 추가 | F01–F05 | 마감 전 수정(접수 순번 보존/재추가 새 순번, 재청구 없음), 확약 복수 개설+잠정 개설, 정확히 만료 시각 수락·타인 제안 ID 차단, 제안 중 재작성 차단·반복 취소 중복 환불 없음, 빈자리 추천·추가 모집·전날 18:00 충원 종료 |

PG 시나리오는 모의 PG 장부(`e2e/.data/mock-pg/payments.json`)의 `chargeAttempts`·`refundAttempts`까지 확인해 이중 청구·이중 환불이 없음을 증명합니다.

---

## 7. 결과와 실패 처리

- 실행마다 `e2e/results/<실행ID>/summary.md`, `summary.json`이 생깁니다.
- 실패한 시나리오는 **브라우저 창을 닫지 않고** 그대로 둡니다(터미널에서 Enter를 누를 때까지).
- `e2e/results/<실행ID>/<시나리오ID>/`에 역할별 전체 화면 스크린샷, `failure.json`(불일치 항목, 단계 기록, 가상 시각, 역할별 최근 API 요청·응답 40건, 관련 클래스·수강생 DB 행, 해당 결제의 PG 장부, 관련 소스 파일 목록)이 저장됩니다.
- **실패해도 테스트나 업무 코드를 자동으로 고치지 않습니다.** 원인 분석과 수정 제안을 먼저 공유하고, 승인 후에만 코드를 바꿉니다.

---

## 8. 결과 확인용 SQL

터미널에서(E2E 스키마만 조회, 읽기 전용):

```bash
npm run e2e:sql
```

```bash
npm run e2e:sql -- --course=12
```

```bash
npm run e2e:sql -- --checkouts
```

```bash
npm run e2e:sql -- --print
```

MySQL 클라이언트로 직접 볼 때(비밀번호는 `e2e/.env.e2e`의 `E2E_DB_PASSWORD`):

```bash
docker exec -it moimyeon-e2e-mysql-e2e-1 mysql -u moimyeon_e2e -p moimyeon_e2e
```

```sql
-- 최근 클래스와 모집 단계
SELECT c.id, c.title, c.status, r.phase, r.closes_at, r.decided_at
FROM courses c LEFT JOIN ranked_recruitments r ON r.course_id = c.id ORDER BY c.id DESC LIMIT 30;

-- 한 클래스의 후보별 상태·인원·미개설 사유
SELECT s.id, k.label, s.status, s.active_count, k.minimum, k.capacity, n.reason
FROM course_slots s JOIN ranked_candidates k ON k.slot_id = s.id
LEFT JOIN ranked_decision_notes n ON n.slot_id = s.id WHERE s.course_id = 12;

-- 신청·배정·결제
SELECT a.id, u.email, a.state, k.label AS assigned, p.state AS payment
FROM ranked_applications a JOIN users u ON u.id = a.user_id
LEFT JOIN ranked_candidates k ON k.slot_id = a.assigned_slot_id
LEFT JOIN ranked_payments p ON p.application_id = a.id WHERE a.course_id = 12;

-- PG 요청(시나리오·재시도 횟수·마지막 오류)
SELECT id, user_id, scenario, state, attempts, last_error FROM gateway_checkouts WHERE course_id = 12;

-- 불변식: 정원(제안 대기 포함) 초과 반이 없어야 함 → 0
SELECT COUNT(*) FROM course_slots s JOIN ranked_candidates c ON c.slot_id = s.id
WHERE (SELECT COUNT(*) FROM ranked_applications a WHERE a.assigned_slot_id = s.id)
    + (SELECT COUNT(*) FROM ranked_offers o WHERE o.target_slot_id = s.id AND o.state = 'PENDING') > c.capacity;
```

---

## 9. 데이터 초기화 (사용자가 원할 때만)

```bash
npm run e2e:reset
```

- 백엔드 제어 API가 **연결된 스키마 이름이 정확히 `moimyeon_e2e`이고 `_e2e`로 끝날 때만** 모든 행을 지웁니다(테이블 구조는 유지). 다른 스키마면 거부합니다.
- E2E 모의 PG 장부 파일(`e2e/.data/mock-pg/payments.json`)도 비웁니다. 개발용 장부는 건드리지 않습니다.

---

## 10. (선택) 기존 MySQL을 쓰는 방법

권장하지 않지만, 별도 컨테이너 없이 이미 떠 있는 MySQL을 쓰고 싶다면 **같은 서버에 별도 스키마**를 만드세요. 개발용 `moimyeon` 스키마를 그대로 쓰면 테스트 데이터가 섞이고 초기화가 불가능합니다.

1. 기존 MySQL에 `moimyeon_e2e` 스키마와 전용 사용자를 만들고 `db/01, 02, 04, 05, 06`을 순서대로 적용
2. `e2e/.env.e2e`에 다음을 설정

```text
E2E_DB_MODE=shared
E2E_DB_PORT=3307
E2E_DB_NAME=moimyeon_e2e
E2E_DB_USER=<전용 사용자>
E2E_DB_PASSWORD=<전용 비밀번호>
```

3. `npm run e2e:up` → MySQL 컨테이너는 띄우지 않고 모의 PG·백엔드·프론트만 띄웁니다.
4. 러너는 연결된 스키마가 `moimyeon_e2e`가 아니면 실행을 거부합니다(정말 다른 스키마를 쓰려면 `--allow-shared`). 초기화는 어떤 경우에도 `_e2e` 스키마에서만 동작합니다.

---

## 11. 문제 해결

| 증상 | 확인 |
|---|---|
| `ECONNREFUSED 127.0.0.1:18080` | 백엔드·프론트가 꺼진 상태(맥 재시동·잠자기, Docker 재시작, 터미널 종료 등). `npm run e2e:status` → `npm run e2e:up` |
| `e2e:up`에서 Docker 오류 | Docker Desktop 실행 여부, `docker info` |
| 백엔드가 안 뜸 | `e2e/.data/logs/backend.log`, 3308 포트 MySQL healthy 여부 |
| 러너가 "E2E 스키마가 아닙니다" | `.env.e2e`의 DB 설정, `curl` 대신 `npm run e2e:status`로 제어 API 응답 확인 |
| HUD가 버튼을 가림 | HUD의 `—` 버튼으로 접기 |
| 화면 클릭이 너무 빨라 안 보임 | `--slow=800 --step` |
