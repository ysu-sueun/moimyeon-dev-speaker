package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 8a: 밀린 만료·완료가 많을 때 스케줄러 처리 시간(6b 보고에서 8단계 지표로 미룸).
 * 강사 100명 × 요청 15건(서로 다른 날, 섭외자 15명)을 실제 서비스로 만들고 강사마다 5건을 수락한 뒤,
 * 시계를 모든 강의가 끝나고 하루 지난 때로 옮겨 sweep() 한 번으로 만료 1,000건 + 완료 500건을 처리한다.
 * 시간은 기준 없이 출력만 하고, 처리 건수·상태·이력 불변식·이중 확정 0을 단정한다.
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlBookingSweepLoadIT {
    static final int INSTRUCTORS = 100, PER_INSTRUCTOR = 15, ACCEPTED = 5;
    static final LocalDate MON = InstructorServiceScenarios.MON;
    final MySqlBookingInstructorIT schema = new MySqlBookingInstructorIT();
    com.zaxxer.hikari.HikariDataSource pool;
    JdbcClient jdbc;
    InstructorServiceScenarios.TestClock clock;
    BookingRequests requests;
    BookingResponses responses;
    BookingSweeper sweeper;

    @BeforeAll void seed() {
        MySqlBookingInstructorIT.start();
        schema.freshDatabase();
        // 시간을 재므로 실제 앱처럼 연결 풀을 쓴다(MySqlBookingSearchLoadIT 와 같은 이유).
        pool = new com.zaxxer.hikari.HikariDataSource();
        pool.setJdbcUrl(MySqlBookingInstructorIT.MYSQL.getJdbcUrl() + "?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true");
        pool.setUsername(MySqlBookingInstructorIT.MYSQL.getUsername());
        pool.setPassword(MySqlBookingInstructorIT.MYSQL.getPassword());
        jdbc = JdbcClient.create(pool);
        var tx = new DataSourceTransactionManager(pool);
        clock = new InstructorServiceScenarios.TestClock();
        var profiles = new InstructorProfiles(jdbc, InstructorServiceScenarios.CATALOG, tx);
        var schedules = new InstructorSchedules(jdbc, InstructorServiceScenarios.POLICY, clock, profiles, tx);
        requests = new BookingRequests(jdbc, InstructorServiceScenarios.POLICY, clock, InstructorServiceScenarios.CATALOG, profiles, schedules, tx);
        responses = new BookingResponses(jdbc, InstructorServiceScenarios.POLICY, schedules, requests, tx);
        sweeper = new BookingSweeper(jdbc, InstructorServiceScenarios.POLICY, requests, tx, 100);   // application.properties 의 sweep-batch 와 같은 값

        var rules = new ArrayList<InstructorSchedules.RuleInput>();
        for (int w = 1; w <= 7; w++) rules.add(InstructorServiceScenarios.rule(w, "08:00", "20:00"));
        for (long c = 1; c <= PER_INSTRUCTOR; c++) user(1000 + c, "섭외자" + c);
        long started = System.nanoTime();
        for (long i = 1; i <= INSTRUCTORS; i++) {
            user(i, "강사" + i);
            profiles.save(i, InstructorServiceScenarios.input());
            schedules.replaceRules(i, rules);
            for (int d = 0; d < PER_INSTRUCTOR; d++) {
                var r = requests.create(1001 + d, BookingRequestScenarios.req(i, BookingRequestScenarios.slot(MON.plusDays(d), "10:00", "12:00")));
                if (d < ACCEPTED) responses.accept(i, r.id(), new BookingResponses.AcceptInput(r.slots().getFirst().id()));
            }
        }
        System.out.printf("[8a 스케줄러] 강사 %d명 × 요청 %d건(그중 %d건 수락)을 서비스로 만듦 (%d ms)%n",
                INSTRUCTORS, PER_INSTRUCTOR, ACCEPTED, (System.nanoTime() - started) / 1_000_000);
    }

    @AfterAll void stop() {
        if (pool != null) pool.close();
        MySqlBookingInstructorIT.stop();
    }

    void user(long id, String name) {
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "u" + id + "@example.test").param("n", name).update();
    }
    long count(String sql) { return jdbc.sql(sql).query(Long.class).single(); }

    @Test void backlogOfExpiriesAndCompletionsIsClearedInOneSweep() {
        assertEquals(INSTRUCTORS * (PER_INSTRUCTOR - ACCEPTED), count("SELECT COUNT(*) FROM booking_requests WHERE status = 'PENDING'"));
        assertEquals(INSTRUCTORS * ACCEPTED, count("SELECT COUNT(*) FROM bookings WHERE status = 'CONFIRMED'"));
        // 모든 강의(마지막은 MON+14 12:00)가 끝나고 하루 뒤: 대기 요청은 모두 기한이 지났고, 확정은 모두 완료 대상이다.
        clock.instant = MON.plusDays(PER_INSTRUCTOR).atStartOfDay(InstructorServiceScenarios.SEOUL).toInstant();
        long started = System.nanoTime();
        var result = sweeper.sweep();
        long ms = (System.nanoTime() - started) / 1_000_000;
        int items = result.expired() + result.completed();
        System.out.printf("[8a 스케줄러] 한 번 실행: 만료 %d건 + 완료 %d건, 실패 %d건, %d ms (건당 %.2f ms, 묶음 100건)%n",
                result.expired(), result.completed(), result.failed(), ms, (double) ms / items);
        assertEquals(new BookingSweeper.Result(INSTRUCTORS * (PER_INSTRUCTOR - ACCEPTED), INSTRUCTORS * ACCEPTED, 0), result);
        assertEquals(0, count("SELECT COUNT(*) FROM booking_requests WHERE status = 'PENDING'"));
        assertEquals(0, count("SELECT COUNT(*) FROM booking_request_slots WHERE status = 'OPEN'"));
        assertEquals(INSTRUCTORS * ACCEPTED, count("SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED'"));
        BookingInvariants.assertHistoryMatchesState(jdbc);
        assertEquals(new BookingInvariants.Overlaps(0, 0), BookingInvariants.doubleBookings(jdbc, InstructorServiceScenarios.POLICY.travelBuffer()));

        long again = System.nanoTime();
        assertEquals(new BookingSweeper.Result(0, 0, 0), sweeper.sweep(), "다시 돌려도 처리할 것이 없다");
        System.out.printf("[8a 스케줄러] 처리할 것이 없을 때 한 번 실행: %.1f ms%n", (System.nanoTime() - again) / 1e6);
    }
}
