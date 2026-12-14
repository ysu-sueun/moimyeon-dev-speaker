# 모의 PG 구현 · 2026-11-24

## 범위와 결정

실제 결제대행사 계약·카드 정보·실제 돈 이동은 없다. mock-pg는 Node.js 24 기본 모듈만 사용하는 별도 HTTP 서버다. API 백엔드는 Java HttpClient로 호출하며, React는 백엔드의 세션·CSRF 경로만 사용한다. 서버 바깥 결제 호출, 멱등 처리, 조회 보정과 보상 환불을 시연한다. 출석·정산·카드 관리·강사 취소 UI는 이번 변경 범위가 아니다.

사업 정책은 기존 MVP를 유지한다. 신청 전 공통 수강료 전액 선결제, 클래스당 한 신청, 후보별 자동 확정 동의, 동일 클래스 상위 이동 시 추가 청구 없음, 첫 수업 전 자발적 취소는 모의 전액 환불. 개설 후 미달은 기존 반을 유지한다. 실서비스 환불 약관 확정을 의미하지 않는다.

신규 접수순은 버튼 클릭 시각이 아니라 PG 승인 뒤 실제 신청 저장 시점의 후보 접수 ID다. 처리 중인 결제는 배정·최소 인원에 포함하지 않는다. 결제가 지연되는 사이 모집이 마감되거나 신청 조건이 바뀌면, 승인된 결제는 신청 접수 대신 자동 보상 환불한다. 결제만 승인된 상황을 접수 완료로 표시하지 않는다.

처리 중 페이지를 닫아도 서버 워커는 계속 처리한다. 이번 버전에는 결제 처리 중 주문 철회 API가 없다. 승인 후 접수되면 기존 신청 취소를 사용할 수 있다. 페이지를 다시 열면 본인 거래 상태를 재조회한다.

## 기존 환경 적용

1. 실행 중인 백엔드·프론트를 종료하고 기존 DB를 백업한다.
2. ZIP의 backend, frontend, db, compose.yaml, mock-pg를 함께 반영한다. 기존 .env와 볼륨을 보존한다.
3. 기존 DB의 moimyeon 스키마에서 db/05_mock_pg.sql을 한 번 실행한다. 01·02·04를 다시 실행하지 않는다. 새 볼륨은 Compose가 01→02→04→05를 자동 적용한다.
4. 프로젝트 최상위 폴더에서:

```powershell
docker compose -p moimyeon-mvp up -d --build mysql mock-pg
docker compose -p moimyeon-mvp ps
```

기존 .env MYSQL_PASSWORD, MYSQL_ROOT_PASSWORD는 유지한다. mock-pg는 127.0.0.1:9091에 공개되고 DB는 기존 3307이다. mock_pg_data 볼륨은 모의 PG 거래 장부다. 백엔드 DB만 초기화하거나 PG 장부만 삭제하면 거래가 어긋날 수 있으므로 둘을 임의로 지우지 않는다. 실제 사용자 카드 정보는 입력하거나 저장하지 않는다.

5. backend 터미널에서 기존 Java 21·Maven·MOIMYEON_DB_PASSWORD 설정 후:

```powershell
mvn spring-boot:run "-Dspring-boot.run.arguments=--server.port=8081"
```

8080을 쓰던 PC는 기존 실행 명령을 유지해도 된다. frontend/vite.config.ts의 target 포트와 맞춘다.

6. frontend 터미널에서 npm.cmd install 후 npm.cmd run dev. 클래스 상세에서 시나리오를 고르고 ‘모의 PG 결제하고 신청’을 누른다.

Docker에서 PG를 빌드하지 않고 로컬 Node로 실행할 수도 있다. 아래 터미널은 켜둔다. 별도 npm install은 없다.

```powershell
cd mock-pg
node server.mjs
```

기본 PG 주소는 http://127.0.0.1:9091, 인증 토큰은 로컬 시연용 local-demo-token이다. 변경 시 Compose/Node의 MOCK_PG_TOKEN과 백엔드 MOIMYEON_MOCK_PG_TOKEN을 일치시킨다. 주소 변경은 MOIMYEON_MOCK_PG_URL을 사용한다. 로컬 테스트용 기본값이며 외부 공개 운영용 설정이 아니다. PG 테스트 시나리오는 개발 시연용 사용자 화면에 노출돼 있다.

## 신청과 재시도

POST /api/courses/{id}/ranked/checkout에 idempotencyKey(UUID), request(기존 지망·동의), scenario를 보낸다. 202 응답은 결제 요청 저장이며 접수 확정이 아니다. GET /api/courses/{id}/ranked/checkouts는 본인 최근 10개 거래만 반환한다. 기존 /ranked/apply는 신규 flow_version=2에서 우회 선결제를 차단한다. flow_version=1은 기존 동작을 유지한다.

새 거래는 gateway_checkouts에 PENDING을 저장한다. 워커는 2초마다 최대 10개를 순차 처리하며, 임대는 30초다. 강사·주문 잠금으로 결과 반영을 직렬화하고 외부 HTTP는 DB 트랜잭션 바깥에서만 호출한다. 중복 워커는 FOR UPDATE SKIP LOCKED와 임대 토큰으로 동일 거래 처리를 줄인다. 외부 호출이 중복돼도 동일 결제 키는 같은 결과를 반환한다. 만료 임대는 다음 워커가 재처리한다.

재시도는 먼저 거래 조회한다. 승인 후 응답 유실은 PG에서 PAID를 확인한 뒤 접수하고 재청구하지 않는다. HTTP 연결·응답 제한은 각각 2초다. 실패 후 지연은 5·10·20·40·60초이며 5회 실패 시 CHARGE_REVIEW/REFUND_REVIEW로 전환해 자동 반복을 멈춘다. 화면 ‘거래 조회 후 안전하게 재시도’가 POST /api/checkouts/{id}/retry로 같은 거래를 다시 확인한다. 불확실한 거래는 새 결제를 막는다.

같은 요청 ID와 같은 내용은 기존 거래를 반환한다. 내용이 다른 키 재사용은 409다. PG가 확인된 신청을 수정할 때는 기존 선결제를 재사용한다. 이미 배정됐거나 진행 제안이 있으면 기존 정책대로 수정할 수 없다.

05 이전의 flow_version=2 선결제는 실제 PG 장부가 없는 과거 내부 시연 데이터다. 기존 신청의 취소·환불은 이전 모의 방식으로 유지하며, 새 PG 방식으로 재신청하려면 기존 신청을 취소한다. 과거 HELD/ALLOCATED를 외부 결제 성공으로 위조·소급 이관하지 않는다.

## 상태

- PENDING → UNKNOWN(외부 결과 불확실) → PAID(승인 기록) → APPLIED(신청 저장)
- 명확한 승인 거절 → DECLINED. 신청은 생성하지 않으며 새 키로 재시도 가능.
- 취소·개설 무산·기회 소진·승인 후 접수 거절 → REFUND_PENDING → REFUNDED
- 실패 누적 → CHARGE_REVIEW 또는 REFUND_REVIEW. 수동 재시도도 같은 키와 조회 보정을 사용.
- 기존 ranked_payments의 HELD/ALLOCATED는 승인된 선결제의 사용 상태다. 신규 PG 거래는 실제 환불 확인 전 REFUND_PENDING이며 PG 완료 후에만 REFUNDED.

취소는 자리·제안을 해제하고 환불 요청을 같은 DB 트랜잭션에 기록한다. 환불 HTTP 실패 때문에 자리를 되살리지 않는다. 환불 성공을 DB에 반영하지 못하고 재실행돼도 조회로 결과를 복구한다. 미개설로 환불되는 정상 PG 거래도 같은 경로다.

## 시나리오

| 선택 | 결과 |
|---|---|
| APPROVE | 정상 승인 |
| DECLINE | 명확한 결제 거절 |
| SERVER_ERROR | 첫 2번 승인 요청 503, 이후 성공 |
| TIMEOUT_BEFORE_APPROVAL | 첫 2번 승인 전 5초 지연 실패, 이후 같은 거래로 성공 |
| TIMEOUT_AFTER_APPROVAL | 승인 장부 저장 후 응답 5초 지연. 백엔드는 2초에 중단하고 조회로 복구 |
| REFUND_ERROR | 승인은 정상, 첫 2번 환불 요청 503, 이후 성공 |
| REFUND_TIMEOUT | 환불 장부 저장 후 첫 응답 5초 지연, 조회로 환불 확인 |

환불 시나리오는 신청 당시 고른 값이 그 거래에 유지된다. 해당 신청을 취소해 재현한다. 상태 확인에는 수 초~재시도 지연이 필요하다.

## 검증

```powershell
# 기본 Java 서비스·정책·회귀 검사. Node·Docker 불필요.
cd backend
mvn test
# Java HTTP 클라이언트와 실제 Node PG 간 테스트. Node 24 필요, Docker 불필요.
mvn -Ppg-it verify
# 실제 MySQL DDL·동시성 + PG 요청 장부 검사. Docker 필요.
mvn -Pmysql-it verify
# PG 서버 자체 프로토콜·영속성 검사
cd ..
node --test mock-pg/server.test.mjs
```

두 Maven IT 프로필은 각각 실행한다. 기본 JUnit 73건(기존 55+결제 서비스 18), Node PG 6건, 실제 Java↔Node HTTP 6건 및 프론트 TypeScript/Vite 빌드를 검증했다. MySQL IT는 05와 PG 관련 검사 3개를 추가한 23회 구성이나 제작 환경에 Docker가 없어 새 버전은 실행하지 못했다. 이전 버전 MySQL 20회 통과 로그와 이번 버전 통과를 혼동하지 않는다.

## 한계와 후속

실제 PG 계약·웹훅·부분 환불·정산·대사·강사 취소 화면·출석은 포함하지 않는다. PG 서버 장부는 파일의 원자적 교체로 보존하며 단일 프로세스용이다. 다중 PG 인스턴스의 공유 저장소·엄밀한 디스크 장애 내구성을 보장하지 않는다. 워커 임대는 중복 실행의 원천 제거가 아니라 멱등 PG와 결합한 재처리 안전장치다. 실결제의 보관·에스크로·정산 규정을 구현했다는 의미가 아니다. 브라우저 전체 E2E는 미검증이며 화면은 빌드와 코드 경로로 확인했다.


### Windows 종료 정리 수정본

HTTP 테스트의 server.log 잠금 오류 수정은 backend/src/test/java/kr/moimyeon/api/MockGatewayHttpIT.java 한 파일만 교체하면 됩니다. 이미 05를 적용했다면 DB 작업은 없습니다. backend에서 mvn -Ppg-it verify로 다시 실행하세요. HTTP 테스트의 정상 기대 개수는 종료 회귀 검사를 포함한 6건입니다.
