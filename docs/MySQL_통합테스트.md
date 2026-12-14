# 실제 MySQL 8.4 통합·동시성 테스트

2026-11-24 추가. 기존 55건은 H2 테스트 DB를 사용한다. H2 MySQL 모드는 MySQL 엔진·InnoDB·실제 DDL·잠금을 동일하게 구현한 것이 아니다. 웹 실행 중 MySQL 연결 여부와 H2 테스트 결과는 독립적이다.

## 실행

Docker Desktop 엔진을 켠다. 현재 앱·프론트·Compose MySQL을 종료할 필요는 없다. JDK 21과 Maven이 있는 PowerShell에서:

```powershell
cd C:\cap\moimyeon-dev\backend
mvn -Pmysql-it verify *> mysql-test-result.log
code mysql-test-result.log
```

기존 55건 H2 검사와 실제 MySQL 검사 20회(8개 테스트 메서드, 경쟁 6개는 각 3회)를 순서대로 수행한다. verify까지 실행해야 한다. mvn test는 기존 H2 검사만 수행한다. 처음에는 의존성과 mysql:8.4 이미지를 내려받으므로 시간이 걸린다. Docker가 없으면 실제 MySQL 검사는 실패하며, 성공처럼 건너뛰지 않는다.

MySQL 부분만 다시 실행:

```powershell
mvn -Pmysql-it failsafe:integration-test failsafe:verify *> mysql-it-only.log
```

위 재실행은 앞서 verify로 test-compile까지 완료한 뒤 사용한다. 소스를 수정했다면 전체 verify 명령을 다시 쓴다.

## 데이터 격리

Testcontainers가 전용 임시 MySQL 8.4 컨테이너와 moimyeon_it DB, 전용 계정을 만든다. MOIMYEON_DB_*나 .env, 애플리케이션 localhost:3307 연결은 사용하지 않는다. 호스트 포트는 자동 할당한다. 테스트마다 해당 컨테이너 안의 테이블만 제거한 뒤 실제 db/moimyeon_mysql84.sql → 02_ranked_mvp.sql → 04_consent_flow.sql을 적용한다. 테스트 종료 시 컨테이너를 정리한다. 사용자가 별도로 DB·비밀번호를 만들거나 기존 DB DDL을 실행할 필요가 없다.

실제 사용자 DB 주소를 테스트에 넣지 않는다. H2의 DROP ALL OBJECTS도 MySQL에 실행하지 않는다.

## 검증 항목

| 항목 | 기대 결과 |
|---|---|
| 실제 DDL·서버 버전·엔진·스케줄러 SQL | MySQL 8.4/InnoDB 및 현재 SQL 실행 가능 |
| 동일 모집 동시 판정 | 배정 이력 1회, 중복 배정 없음 |
| 같은 강사의 서로 겹치는 다른 클래스 동시 판정 | 확정 일정은 하나만 선택 |
| 마지막 자리 동일 제안 동시 수락 | 1개 요청만 성공, 예약+배정 정원 초과 없음 |
| 정확한 만료 시각 수락 vs 만료 sweep | 수락 불가, 해당 후보 철회, 다음 신청자 제안 |
| 신청 취소 vs 제안 수락 | 최종 취소·환불, 취소자 재배정 없음 |
| 마감 시각 신청 vs 판정 | 판정 전에는 마감 거절, 판정 뒤에는 잔여석 신청 허용. 두 직렬 순서에 맞는 결과 |
| 실제 CHECK 제약으로 배정 이력 저장 실패 | 판정·배정·모의 결제 전체 롤백 |

각 경쟁은 CountDownLatch로 출발을 맞춘 독립 스레드·연결에서 서비스의 실제 트랜잭션을 호출한다. 모든 SQL 예외·타임아웃은 실패로 보고한다. 예상된 409 상태 경쟁만 허용한다. 정원 검사에는 배정 인원과 PENDING 예약을 합산한다.

## 결과 읽기

기존 검사: target/surefire-reports. 실제 MySQL 검사: target/failsafe-reports/kr.moimyeon.api.MySqlConsentIT.txt 및 failsafe-summary.xml. BUILD SUCCESS만 보지 말고 MySqlConsentIT의 Tests run=20, Failures=0, Errors=0, Skipped=0을 확인한다. Docker 연결 실패·이미지 다운로드 실패는 로직 실패와 구분하되 검사 통과로 표시하지 않는다.

## 범위와 한계

서비스+실제 DDL+Spring JDBC 트랜잭션 검사다. HTTP 인증·CSRF·브라우저 E2E, 실제 PG, 부하 시험, 다중 JVM·장애 강제 종료 시험은 아니다. 3회 반복은 가능한 모든 인터리빙을 보장하지 않는다. 현재 phase·상태와 잠금 정책의 회귀 검사에 사용한다. Docker/MySQL이 없는 제작 환경에서는 컴파일과 기존 H2 검사까지만 확인할 수 있으므로 실제 MySQL 통과 여부는 학교 PC 실행 결과로 확정해야 한다.
