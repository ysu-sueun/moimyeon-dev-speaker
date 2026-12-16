package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 5단계 동시 요청 (Testcontainers MySQL 8.4 + db/schema.sql).
 * 동시성 확인 방법: 테스트가 먼저 강사 행을 잠근 채로 요청 스레드 N개를 출발시키고, MySQL performance_schema.data_lock_waits 에서
 * N개가 모두 그 잠금을 기다리는 것을 본 뒤에 풀어 준다. 즉 N개 요청이 같은 순간에 같은 강사 행 앞에 줄 서 있었음을 DB 가 확인해 준다.
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlBookingRequestConcurrencyIT {
    static final long ME = 1;
    static final int THREADS = 10;
    static final LocalDate MON = InstructorServiceScenarios.MON;
    final MySqlBookingInstructorIT schema = new MySqlBookingInstructorIT();
    DataSource ds;
    DataSource root;
    JdbcClient jdbc;
    DataSourceTransactionManager transactions;
    BookingRequests requests;

    @BeforeAll void start() {
        MySqlBookingInstructorIT.start();
        // 잠금 대기 관찰용 관리자 연결(일회용 컨테이너의 root). 서비스는 일반 계정으로 돈다.
        root = new DriverManagerDataSource(MySqlBookingInstructorIT.MYSQL.getJdbcUrl(), "root", MySqlBookingInstructorIT.MYSQL.getPassword());
    }
    @AfterAll void stop() { MySqlBookingInstructorIT.stop(); }

    @BeforeEach void setUp() {
        ds = schema.freshDatabase();
        jdbc = JdbcClient.create(ds);
        transactions = new DataSourceTransactionManager(ds);
        var clock = Clock.fixed(InstructorServiceScenarios.TODAY.atTime(9, 0).atZone(InstructorServiceScenarios.SEOUL).toInstant(), InstructorServiceScenarios.SEOUL);
        var profiles = new InstructorProfiles(jdbc, InstructorServiceScenarios.CATALOG, transactions);
        var schedules = new InstructorSchedules(jdbc, InstructorServiceScenarios.POLICY, clock, profiles, transactions);
        requests = new BookingRequests(jdbc, InstructorServiceScenarios.POLICY, clock, InstructorServiceScenarios.CATALOG, profiles, schedules, transactions);
        for (long id = 1; id <= 1 + THREADS; id++)
            jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                    .param("id", id).param("e", "c" + id + "@example.test").param("n", "사용자" + id).update();
        profiles.save(ME, InstructorServiceScenarios.input());
        schedules.replaceRules(ME, List.of(InstructorServiceScenarios.rule(1, "09:00", "18:00")));
    }

    /** 잠금을 기다리는 트랜잭션 수. data_lock_waits 는 (기다리는 쪽, 막는 쪽) 쌍마다 1행이라 앞 줄의 대기자도 막는 쪽으로 잡힌다(10명이면 55행). */
    long waitingOnLocks() {
        return JdbcClient.create(root).sql("SELECT COUNT(DISTINCT REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits")
                .query(Long.class).single();
    }

    /** clients[i] 가 동시에 같은 시간 요청을 보낸다. 결과: 성공이면 "201", 409 면 "409", 그 밖은 예외 이름. */
    List<String> raceCreates(long[] clients) throws Exception {
        var tx = InstructorLock.readCommitted(transactions);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(clients.length + 1);
        try {
            var holder = pool.submit(() -> tx.executeWithoutResult(s -> {
                InstructorLock.lock(jdbc, ME);
                locked.countDown();
                try { release.await(30, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(locked.await(10, TimeUnit.SECONDS));
            var futures = new ArrayList<Future<String>>();
            for (long client : clients) futures.add(pool.submit(() -> {
                try {
                    requests.create(client, BookingRequestScenarios.req(ME, BookingRequestScenarios.slot(MON, "10:00", "12:00")));
                    return "201";
                } catch (ApiErrors.Conflict e) { return "409"; }
                catch (ResponseStatusException e) { return String.valueOf(e.getStatusCode().value()); }
            }));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            long waiting;
            while ((waiting = waitingOnLocks()) < clients.length && System.nanoTime() < deadline) Thread.sleep(20);
            System.out.printf("[5단계 동시] 강사 행 잠금을 동시에 기다린 요청 %d개 (기대 %d)%n", waiting, clients.length);
            assertEquals(clients.length, waiting, "모든 요청 스레드가 같은 강사 행 잠금 앞에서 기다려야 동시 실행으로 본다");
            for (var f : futures) assertFalse(f.isDone(), "잠금을 푸기 전에는 끝나지 않음");
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            var out = new ArrayList<String>();
            for (var f : futures) out.add(f.get(30, TimeUnit.SECONDS));
            return out;
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    @Test void sameClientSubmittingTenTimesAtOnceGetsExactlyOnePendingRequest() throws Exception {
        long[] same = new long[THREADS];
        Arrays.fill(same, 2);
        var results = raceCreates(same);
        assertEquals(1, results.stream().filter("201"::equals).count(), results.toString());
        assertEquals(THREADS - 1, results.stream().filter("409"::equals).count(), results.toString());
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM booking_requests WHERE client_id = 2 AND status = 'PENDING'").query(Long.class).single());
        assertEquals(2, jdbc.sql("SELECT COUNT(*) FROM booking_status_history").query(Long.class).single(), "요청 1 + 희망 일정 1, 실패한 시도는 이력 없음");
        System.out.println("[5단계 동시] 같은 섭외자 10건 동시 → " + results);
    }

    @Test void tenClientsAskingForTheSameTimeAtOnceAllGetPendingRequests() throws Exception {
        long[] clients = new long[THREADS];
        for (int i = 0; i < THREADS; i++) clients[i] = 2 + i;
        var results = raceCreates(clients);
        assertEquals(Collections.nCopies(THREADS, "201"), results, "결정 005 D4: 대기 요청은 시간을 잡지 않음");
        assertEquals(THREADS, jdbc.sql("SELECT COUNT(*) FROM booking_requests WHERE status = 'PENDING'").query(Long.class).single());
        System.out.println("[5단계 동시] 다른 섭외자 10명 같은 시간 동시 → " + results);
    }

    @Test void databaseUniqueKeyAloneRejectsASecondPendingRequest() {
        // 잠금이 없다고 가정한 마지막 방어선: 같은 섭외자·강사 PENDING 두 번째 행을 직접 넣으면 uk_one_pending 이 막는다.
        requests.create(2, BookingRequestScenarios.req(ME, BookingRequestScenarios.slot(MON, "10:00", "12:00")));
        var e = assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> jdbc.sql("""
                INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,audience,expected_headcount,
                  sido,sigungu,address_detail,status,response_due_at) VALUES(2,1,'기관','담당','010-1111-2222','주제','대상',10,'SEOUL','중구','주소','PENDING',NOW())""").update());
        assertTrue(e.getMessage().contains("uk_one_pending"), e.getMessage());
    }
}
