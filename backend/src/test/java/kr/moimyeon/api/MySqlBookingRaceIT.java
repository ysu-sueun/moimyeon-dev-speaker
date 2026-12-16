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
 * 6b 동시 경합 (요구서 7장 "동시성", 결정 006). Testcontainers MySQL 8.4 + db/schema.sql.
 * 동시성 확인 방법: 매 라운드 테스트가 먼저 강사 행을 잠그고 참가자(스레드) N개를 출발시킨 뒤, performance_schema.data_lock_waits 에서
 * N개 트랜잭션이 모두 그 잠금을 기다리는 것을 확인하고 나서 푼다. 각 참가자는 잠금 전에 할 일(후보 조회 등)을 이미 마친 상태다.
 * 두 참가자 경합은 라운드마다 줄 서는 순서를 바꿔, 어느 쪽이 먼저 잠금을 얻든 결과가 맞는지 둘 다 확인한다.
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlBookingRaceIT {
    static final long ME = 1;
    static final LocalDate MON = InstructorServiceScenarios.MON;
    static final Duration BUFFER = InstructorServiceScenarios.POLICY.travelBuffer();
    final MySqlBookingInstructorIT schema = new MySqlBookingInstructorIT();
    DataSource ds, root;
    JdbcClient jdbc;
    DataSourceTransactionManager transactions;
    InstructorServiceScenarios.TestClock clock;
    InstructorProfiles profiles;
    InstructorSchedules schedules;
    BookingRequests requests;
    BookingResponses responses;
    long nextUser = 100;

    @BeforeAll void start() {
        MySqlBookingInstructorIT.start();
        root = new DriverManagerDataSource(MySqlBookingInstructorIT.MYSQL.getJdbcUrl(), "root", MySqlBookingInstructorIT.MYSQL.getPassword());
    }
    @AfterAll void stop() { MySqlBookingInstructorIT.stop(); }

    @BeforeEach void setUp() {
        ds = schema.freshDatabase();
        jdbc = JdbcClient.create(ds);
        transactions = new DataSourceTransactionManager(ds);
        clock = new InstructorServiceScenarios.TestClock();
        profiles = new InstructorProfiles(jdbc, InstructorServiceScenarios.CATALOG, transactions);
        schedules = new InstructorSchedules(jdbc, InstructorServiceScenarios.POLICY, clock, profiles, transactions);
        requests = newRequests(clock);
        responses = new BookingResponses(jdbc, InstructorServiceScenarios.POLICY, schedules, requests, transactions);
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(1,'t@example.test','test-only','강사','010-0000-0000','USER')").update();
        profiles.save(ME, InstructorServiceScenarios.input());
        var rules = new ArrayList<InstructorSchedules.RuleInput>();
        for (int w = 1; w <= 7; w++) rules.add(InstructorServiceScenarios.rule(w, "08:00", "20:00"));
        schedules.replaceRules(ME, rules);
    }

    BookingRequests newRequests(java.time.Clock c) {
        return new BookingRequests(jdbc, InstructorServiceScenarios.POLICY, c, InstructorServiceScenarios.CATALOG, profiles, schedules, transactions);
    }
    long user() {
        long id = nextUser++;
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "u" + id + "@example.test").param("n", "섭외자" + id).update();
        return id;
    }
    BookingRequests.Detail request(long client, LocalDateTime s, LocalDateTime e) {
        return requests.create(client, BookingRequestScenarios.req(ME, new BookingRequests.SlotInput(s, e)));
    }
    String status(long request) { return jdbc.sql("SELECT status FROM booking_requests WHERE id = :id").param("id", request).query(String.class).single(); }
    long count(String sql) { return jdbc.sql(sql).query(Long.class).single(); }

    /** first 가 먼저 줄 서는 순서로 둘을 경합시키고, 결과는 [a, b] 순서로 돌려준다. */
    List<String> pair(Callable<?> a, Callable<?> b, boolean aFirst) throws Exception {
        if (aFirst) return race(List.of(a, b), true);
        var r = race(List.of(b, a), true);
        return List.of(r.get(1), r.get(0));
    }

    /** 결과 문자열: 성공 "OK", 실패 "409:<사유 앞부분>" 등. */
    static String outcome(Callable<?> action) {
        try { action.call(); return "OK"; }
        catch (ApiErrors.Conflict e) { return "409:" + e.getMessage(); }
        catch (ResponseStatusException e) { return e.getStatusCode().value() + ":" + e.getReason(); }
        catch (Exception e) { return "ERROR:" + e; }
    }

    long waitingOnLocks() {
        return JdbcClient.create(root).sql("SELECT COUNT(DISTINCT REQUESTING_ENGINE_TRANSACTION_ID) FROM performance_schema.data_lock_waits")
                .query(Long.class).single();
    }

    /** 강사 행을 잠근 채 참가자를 모두 출발시키고, N개가 같은 잠금을 기다리는 것을 DB 에서 확인한 뒤 푼다. */
    List<String> race(List<Callable<?>> racers) throws Exception { return race(racers, false); }

    /**
     * staged = true 면 참가자를 하나씩 출발시켜 앞 참가자가 잠금 줄에 선 것을 확인한 뒤 다음을 출발시킨다.
     * 풀 때는 모두 같은 잠금을 기다리고 있으므로 동시 경합이고, 줄 선 순서만 정해 둔다(순서마다 결과를 확인하려고).
     */
    List<String> race(List<Callable<?>> racers, boolean staged) throws Exception {
        var tx = InstructorLock.readCommitted(transactions);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(racers.size() + 1);
        try {
            var holder = pool.submit(() -> tx.executeWithoutResult(s -> {
                InstructorLock.lock(jdbc, ME);
                locked.countDown();
                try { release.await(60, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(locked.await(10, TimeUnit.SECONDS));
            var futures = new ArrayList<Future<String>>();
            for (var r : racers) {
                futures.add(pool.submit(() -> outcome(r)));
                if (!staged) continue;
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (waitingOnLocks() < futures.size() && System.nanoTime() < until) Thread.sleep(5);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30), waiting;
            while ((waiting = waitingOnLocks()) < racers.size() && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(racers.size(), waiting, "모든 참가자가 같은 강사 행 잠금 앞에서 기다려야 동시 실행으로 본다");
            for (var f : futures) assertFalse(f.isDone());
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            var out = new ArrayList<String>();
            for (var f : futures) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    void assertNoDoubleBooking() {
        assertEquals(new BookingInvariants.Overlaps(0, 0), BookingInvariants.doubleBookings(jdbc, BUFFER), "이중 확정·이동 여유 침범 0");
        BookingInvariants.assertHistoryMatchesState(jdbc);
    }

    // ---------- 1. 같은 시간 요청 2건 동시 수락 ----------

    @Test void twoAcceptsForTheSameTimeConfirmOnlyOne() throws Exception {
        int rounds = 10;
        var tally = new TreeMap<String, Integer>();
        for (int round = 0; round < rounds; round++) {
            LocalDateTime s = MON.plusDays(round / 2).atTime(round % 2 == 0 ? 9 : 14, 0);
            var a = request(user(), s, s.plusHours(2));
            var b = request(user(), s, s.plusHours(2));
            var results = pair(
                    () -> responses.accept(ME, a.id(), new BookingResponses.AcceptInput(a.slots().getFirst().id())),
                    () -> responses.accept(ME, b.id(), new BookingResponses.AcceptInput(b.slots().getFirst().id())), round % 2 == 0);
            assertEquals(1, results.stream().filter("OK"::equals).count(), results.toString());
            var statuses = List.of(status(a.id()), status(b.id()));
            assertTrue(statuses.containsAll(List.of("ACCEPTED", "CLOSED_BY_CONFLICT")), statuses.toString());
            tally.merge(results.get(0).equals("OK") ? "a 확정" : "b 확정", 1, Integer::sum);
            results.stream().filter(r -> !r.equals("OK")).forEach(r -> tally.merge(r, 1, Integer::sum));
        }
        assertEquals(rounds, count("SELECT COUNT(*) FROM bookings"));
        assertTrue(tally.containsKey("a 확정") && tally.containsKey("b 확정"), "두 순서 모두 확인: " + tally);
        assertNoDoubleBooking();
        System.out.printf("[6b 경합1] 같은 시간 2건 동시 수락 %d라운드: 확정 %d건, 진 쪽 결과 %s%n", rounds, rounds, tally);
    }

    // ---------- 2. 일부만 겹치는 20건 동시 수락 ----------

    @Test void twentyPartlyOverlappingAcceptsConfirmOnlyACompatibleSet() throws Exception {
        var random = new Random(20_2030);
        int rounds = 5, accepted = 0, refused = 0;
        var clients = new ArrayList<Long>();
        for (int i = 0; i < 20; i++) clients.add(user());
        for (int round = 0; round < rounds; round++) {
            LocalDate day = MON.plusDays(round);
            var reqs = new ArrayList<BookingRequests.Detail>();
            for (long c : clients) {
                LocalDateTime s = day.atTime(8, 0).plusMinutes(30L * random.nextInt(20));
                LocalDateTime e = s.plusMinutes(30L * (2 + random.nextInt(4)));
                if (e.isAfter(day.atTime(20, 0))) e = day.atTime(20, 0);
                reqs.add(request(c, s, e));
            }
            var racers = new ArrayList<Callable<?>>();
            for (var r : reqs) racers.add(() -> responses.accept(ME, r.id(), new BookingResponses.AcceptInput(r.slots().getFirst().id())));
            var results = race(racers);
            var bookings = jdbc.sql("SELECT starts_at, ends_at FROM bookings WHERE starts_at >= :d AND starts_at < :n")
                    .param("d", day.atStartOfDay()).param("n", day.plusDays(1).atStartOfDay())
                    .query((rs, n) -> new TimeRange(rs.getObject(1, LocalDateTime.class), rs.getObject(2, LocalDateTime.class))).list();
            long ok = results.stream().filter("OK"::equals).count();
            assertEquals(ok, bookings.size(), "성공 응답 수 = 확정 수");
            for (int i = 0; i < reqs.size(); i++) {
                var r = reqs.get(i);
                TimeRange slot = new TimeRange(r.slots().getFirst().startsAt(), r.slots().getFirst().endsAt());
                if (results.get(i).equals("OK")) { assertEquals("ACCEPTED", status(r.id())); continue; }
                assertTrue(results.get(i).startsWith("409:"), results.get(i));
                assertEquals("CLOSED_BY_CONFLICT", status(r.id()), "확정 못 한 요청은 자동 마감");
                assertTrue(bookings.stream().anyMatch(b -> b.widen(BUFFER).overlaps(slot)), "마감된 요청은 실제로 어떤 확정과 겹침(± 여유)");
            }
            accepted += (int) ok;
            refused += (int) (reqs.size() - ok);
        }
        assertNoDoubleBooking();
        System.out.printf("[6b 경합2] 일부만 겹치는 20건 동시 수락 × %d라운드: 확정 %d건, 409 후 자동 마감 %d건, 이중 확정 0%n", rounds, accepted, refused);
    }

    // ---------- 3. 외부 일정 등록 vs 같은 시간 수락 ----------

    @Test void blockAndAcceptForTheSameTimeNeverBothSucceed() throws Exception {
        int rounds = 10, blockWon = 0, acceptWon = 0;
        for (int round = 0; round < rounds; round++) {
            LocalDateTime s = MON.plusDays(round / 2).atTime(round % 2 == 0 ? 9 : 14, 0);
            var r = request(user(), s, s.plusHours(2));
            var results = pair(
                    () -> responses.accept(ME, r.id(), new BookingResponses.AcceptInput(r.slots().getFirst().id())),
                    () -> schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", s.plusHours(1), s.plusHours(3), null)), round % 2 == 0);
            assertEquals(1, results.stream().filter("OK"::equals).count(), results.toString());
            if (results.get(0).equals("OK")) {
                acceptWon++;
                assertTrue(results.get(1).startsWith("409:확정된 강의와 겹치는"), results.get(1));
            } else {
                blockWon++;
                assertTrue(results.get(0).startsWith("409:이 시간은 지금 수락할 수 없습니다: 다른 일정 있음"), results.get(0));
                assertEquals("PENDING", status(r.id()), "D13: 요청은 그대로 두고 강사가 거절");
            }
        }
        assertEquals(acceptWon, count("SELECT COUNT(*) FROM bookings"));
        assertEquals(blockWon, count("SELECT COUNT(*) FROM schedule_blocks"));
        assertTrue(acceptWon > 0 && blockWon > 0, "두 순서 모두 확인");
        assertNoDoubleBooking();
        System.out.printf("[6b 경합3] 외부 일정 vs 수락 %d라운드: 수락이 이김 %d, 외부 일정이 이김 %d, 둘 다 성공 0%n", rounds, acceptWon, blockWon);
    }

    // ---------- 4. 새 요청 생성 vs 다른 요청 수락 ----------

    @Test void aNewRequestRacingAnAcceptIsRefusedOrClosedAtOnce() throws Exception {
        int rounds = 10, refused = 0, closed = 0;
        long latecomer = user();
        for (int round = 0; round < rounds; round++) {
            LocalDateTime s = MON.plusDays(round / 2).atTime(round % 2 == 0 ? 9 : 14, 0);
            var a = request(user(), s, s.plusHours(2));
            var results = pair(
                    () -> responses.accept(ME, a.id(), new BookingResponses.AcceptInput(a.slots().getFirst().id())),
                    () -> request(latecomer, s.plusMinutes(30), s.plusMinutes(90)), round % 2 == 0);
            assertEquals("OK", results.get(0), "수락은 항상 성공(대기 요청은 시간을 잡지 않음)");
            var mine = jdbc.sql("SELECT status FROM booking_requests WHERE client_id = :c ORDER BY id DESC").param("c", latecomer)
                    .query(String.class).list();
            if (results.get(1).equals("OK")) {
                closed++;
                assertEquals("CLOSED_BY_CONFLICT", mine.getFirst(), "먼저 들어간 새 요청은 수락과 함께 즉시 자동 마감");
            } else {
                refused++;
                assertTrue(results.get(1).startsWith("409:선택한 희망 일정 중 요청할 수 없는"), results.get(1));
            }
            assertEquals(0, count("SELECT COUNT(*) FROM booking_requests WHERE client_id = " + latecomer + " AND status = 'PENDING'"),
                    "확정된 시간에 대기 요청이 남지 않음");
        }
        assertTrue(refused > 0 && closed > 0, "두 순서 모두 확인");
        assertNoDoubleBooking();
        System.out.printf("[6b 경합4] 새 요청 vs 수락 %d라운드: 새 요청 409 %d, 새 요청 생성 후 즉시 자동 마감 %d%n", rounds, refused, closed);
    }

    // ---------- 5. 응답 기한 만료 vs 수락 ----------

    @Test void expiryAndAcceptRacingLeaveOneFinalState() throws Exception {
        int rounds = 10, acceptWon = 0, expiryWon = 0;
        for (int round = 0; round < rounds; round++) {
            LocalDateTime s = MON.plusDays(round / 2).atTime(round % 2 == 0 ? 9 : 14, 0);
            var r = request(user(), s, s.plusHours(2));
            // 수락하는 쪽 시계는 기한 1분 전, 만료 스케줄러 쪽 시계는 기한 1분 뒤: 스케줄러가 후보로 고른 뒤 수락이 먼저 끝날 수 있는 상황
            var acceptClock = new InstructorServiceScenarios.TestClock();
            acceptClock.instant = r.responseDueAt().minusMinutes(1).atZone(InstructorServiceScenarios.SEOUL).toInstant();
            var sweepClock = new InstructorServiceScenarios.TestClock();
            sweepClock.instant = r.responseDueAt().plusMinutes(1).atZone(InstructorServiceScenarios.SEOUL).toInstant();
            var acceptSide = new BookingResponses(jdbc, InstructorServiceScenarios.POLICY, schedules, newRequests(acceptClock), transactions);
            var sweeper = new BookingSweeper(jdbc, InstructorServiceScenarios.POLICY, newRequests(sweepClock), transactions, 100);
            var swept = new BookingSweeper.Result[1];
            var results = pair(
                    () -> acceptSide.accept(ME, r.id(), new BookingResponses.AcceptInput(r.slots().getFirst().id())),
                    () -> swept[0] = sweeper.sweep(), round % 2 == 0);
            assertEquals("OK", results.get(1));
            String finalStatus = status(r.id());
            long terminalRows = count("SELECT COUNT(*) FROM booking_status_history WHERE entity_type = 'REQUEST' AND entity_id = " + r.id() + " AND from_status = 'PENDING'");
            assertEquals(1, terminalRows, "끝 상태로 가는 이력은 1행");
            long bookingRows = count("SELECT COUNT(*) FROM bookings WHERE request_id = " + r.id());
            if (results.get(0).equals("OK")) {
                acceptWon++;
                assertEquals(List.of("ACCEPTED", 1L, 0), List.of(finalStatus, bookingRows, swept[0].expired()));
            } else {
                expiryWon++;
                assertTrue(results.get(0).startsWith("409:이미 '만료'"), results.get(0));
                assertEquals(List.of("EXPIRED", 0L, 1), List.of(finalStatus, bookingRows, swept[0].expired()));
            }
        }
        assertTrue(acceptWon > 0 && expiryWon > 0, "두 순서 모두 확인");
        assertNoDoubleBooking();
        System.out.printf("[6b 경합5] 만료 vs 수락 %d라운드: 수락이 이김 %d, 만료가 이김 %d, 최종 상태는 매번 하나%n", rounds, acceptWon, expiryWon);
    }
}
