> **3b단계 안내 (2026-12-16)**: 모이면은 **일정을 먼저 확인하는 강사 섭외 플랫폼**으로 바뀌는 중입니다.
> 아래 내용은 이전 **모집형** 서비스 설명이고, 여기 나오는 모집·결제 코드와 테스트(`test-ranked.cmd`, `mysql-it`, `workflow-it` 등)는 3a·3b단계에서 지웠습니다.
> 여기서 가리키는 `docs/` 문서는 [`docs/보관/모집형/`](docs/보관/모집형/README.md)으로 옮겼습니다. 이 파일은 8단계에서 새 서비스 설명으로 다시 씁니다.
> 지금 진행 상황: [단계별 결과](docs/강사섭외/05-단계별-결과.md)

# 모이면 · 모의 PG 연동 MVP (2026-11-24)

이번 버전은 별도 Node 모의 PG와 승인 후 신청 접수, 조회 보정·재시도·환불 워커를 포함합니다. 기존 DB는 **db/05_mock_pg.sql을 한 번** 적용하고 `docker compose -p moimyeon-mvp up -d --build mysql mock-pg`로 실행하세요. 기존 .env와 볼륨은 보존합니다. 전체 안내는 [모의 PG 구현과 실행](docs/모의PG_구현과_실행.md)을 먼저 읽어주세요.

실제 결제·카드·강사 정산은 없습니다. 기존 55건에 결제 서비스 18건을 추가한 JUnit 73건, Node 프로토콜 6건, Java↔Node HTTP 6건을 확인했습니다. 새 MySQL 23회 검사는 실행 환경에서 별도 확인해야 합니다.

아래 이전 안내 중 결제 관련 설명은 위 문서를 우선합니다.

# 모이면 · Spring Boot + React MVP
동일 계정으로 강사와 수강생 역할을 사용합니다. 여러 일정 후보의 최소·최대 인원, 선호도, 자동 수강 확정 동의를 반영해 개설과 배정을 결정합니다.

## 준비
Java 21, Maven, Node.js 24, Docker Desktop을 사용합니다. backend/test-ranked.cmd의 순수 배정 테스트에는 JDK 21만 필요합니다. JUnit 테스트는 Maven이 필요하며 H2를 자동으로 사용합니다.

## 로컬 실행
1. 루트 .env.example을 .env로 복사하고 MYSQL_PASSWORD, MYSQL_ROOT_PASSWORD를 설정합니다.
2. 루트에서 docker compose -p moimyeon-mvp up -d mysql을 실행합니다.
3. 기존 MySQL 볼륨은 db/04_consent_flow.sql을 Workbench에서 한 번 실행합니다. 기존 환경에 ranked 테이블이 없다면 먼저 db/02_ranked_mvp.sql을 적용합니다.
4. backend 터미널의 PowerShell에서 $env:MOIMYEON_DB_PASSWORD = '실제 MYSQL_PASSWORD 값'을 지정하고 mvn spring-boot:run을 실행합니다. CMD에서는 set "MOIMYEON_DB_PASSWORD=실제값"을 사용합니다.
5. frontend의 별도 터미널에서 npm.cmd install 후 npm.cmd run dev를 실행합니다.
6. http://localhost:5173 에서 가입하고 내 정보에서 강사 소개를 등록합니다. 강사 공간에서 새 모집을 만듭니다.

프런트·백엔드 종료는 각 터미널 Ctrl+C, MySQL 종료는 루트에서 docker compose -p moimyeon-mvp down입니다. 볼륨 삭제 옵션은 데이터도 삭제합니다.

## 새 동의 흐름
후보별 자동 확정 동의와 지망순위는 따로 저장합니다. 신청 시 모의 선결제 후, 확약으로 개설 가능한 조합을 우선 결정합니다. 추가 수락이 필요한 후보는 잠정 선택하며, 응답 기한 동안 자리를 예약합니다. 거절·만료는 해당 후보만 철회하고 다른 후보를 계속 검토합니다. 최종 개설 뒤에도 첫 수업 전날 18시까지 충원을 계속합니다. 기존 모집은 flow_version=1로 유지되며 새 등록은 2입니다.

## 테스트
- 탐색용 시연 데이터는 `e2e` 폴더에서 `npm ci`를 실행한 뒤 프로젝트 루트에서 `node db/seed-demo.mjs --apply`로 추가합니다. 루트 `.env`의 `MYSQL_PASSWORD`와 로컬 MySQL(`127.0.0.1:3307/moimyeon`)의 앱 계정 SELECT·INSERT 권한이 필요합니다. DB에 `06_decision_notes.sql`까지 적용되어 있어야 합니다.
- 시연 클래스 56개와 가상 강사·수강생이 추가됩니다. 데이터는 한 트랜잭션으로 저장하며 같은 시연 계정으로 다시 실행하면 중복 추가를 건너뜁니다. 시연 로그인은 `host07@demo.moimyeon.invalid` 또는 `student01@demo.moimyeon.invalid`, 비밀번호는 `Moimyeon-demo-26!`입니다.
- 시연 신청의 모의 결제 상태는 화면 탐색용 스냅샷입니다. 결제 워커·PG 장부를 확인하는 시연은 별도 신규 신청이나 Visual E2E로 진행합니다.
- backend에서 mvn test. 자동 동의·제안·환불·충원·동시성·롤백 서비스 검사 및 순수 배정 정책 회귀 검사를 수행합니다.
- Windows PowerShell에서 .\test-ranked.cmd. 파일 시나리오와 전수 대조 400건을 실행합니다.
- frontend에서 npm.cmd run build. 타입 검사와 배포용 번들을 확인합니다.

구현 범위, 운영값, 예제와 남은 검증은 MVP.md, docs의 네 개정 문서에 있습니다. PG·실제 결제·외부 알림·강사 정산은 모의 또는 후속 범위입니다.

## 2026-11-19 복합 정책 검사

확정 유지 정책 비교와 추가 10개 검사는 docs/정책비교와_복합테스트.md를 참고하세요. 전체 55건 통과. backend에서 mvn test 또는 mvn "-Dtest=ConsentFlowTest" test로 실행합니다. 실제 MySQL 경쟁 검사는 미실행입니다.

## 실제 MySQL 통합·동시성 검사 (2026-11-24)

Docker Desktop을 켜고 backend에서 `mvn -Pmysql-it verify`를 실행합니다. 임시 MySQL 8.4 컨테이너를 자동 생성하며 앱용 DB와 .env는 사용하지 않습니다. 기존 H2 55건과 별도의 MySQL 20회 검사를 수행합니다. 설치·로그 저장·실패 구분은 `docs/MySQL_통합테스트.md`를 참고하세요. Docker가 없을 때 MySQL 검사를 성공으로 생략하지 않습니다.
