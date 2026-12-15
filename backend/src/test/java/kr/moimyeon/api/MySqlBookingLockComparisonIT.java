package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 결정 006 증명: 동시 수락 경합 방지 방식 세 가지를 같은 부하로 비교한다(요구서 7장 "경합 방식별 정확성과 처리 시간").
 * <ul>
 *   <li>세 방식은 이 테스트에만 있는 단순화한 수락 구현이다(상태 확인 → 겹침 조회 → 확정 저장). 실제 코드(BookingResponses)는 맨 아래 줄에 참고로 같이 잰다.</li>
 *   <li>부하: 라운드마다 새 강사 1명에게 일부만 겹치는 대기 요청 20건을 넣고, 20개 스레드가 출발선(CyclicBarrier)에서 동시에 수락한다.</li>
 *   <li>"생각 시간": 겹침 조회와 저장 사이에 다른 일을 하는 시간. 세 방식에 똑같이 준다(0ms, 5ms).</li>
 *   <li>예비 방어(같은 시작 시각 유니크 키)는 세 방식 모두 켜져 있다. 걸리면 그 수락은 실패로 센다.</li>
 * </ul>
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlBookingLockComparisonIT {
    enum Mode { NO_LOCK("잠금 없음"), CONDITIONAL_ONLY("조건부 UPDATE만"), INSTRUCTOR_LOCK("강사 행 잠금"), REAL("실제 구현(BookingResponses)");
        final String label; Mode(String label) { this.label = label; } }
    static final int REQUESTS = 20, ROUNDS = 10;
    static final LocalDate DAY = InstructorServiceScenarios.MON;
    static final Duration BUFFER = InstructorServiceScenarios.POLICY.travelBuffer();
    final MySqlBookingInstructorIT schema = new MySqlBookingInstructorIT();
    HikariDataSource pool;
    JdbcClient jdbc;
    TransactionTemplate tx;
    BookingResponses real;
    long nextUser = 1;
    final List<Long> clients = new ArrayList<>();

    @BeforeAll void start() {
        MySqlBookingInstructorIT.start();
        schema.freshDatabase();
        pool = new HikariDataSource();
        pool.setJdbcUrl(MySqlBookingInstructorIT.MYSQL.getJdbcUrl() + "?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true");
        pool.setUsername(MySqlBookingInstructorIT.MYSQL.getUsername());
        pool.setPassword(MySqlBookingInstructorIT.MYSQL.getPassword());
        pool.setMaximumPoolSize(REQUESTS + 5);
        jdbc = JdbcClient.create(pool);
        var transactions = new DataSourceTransactionManager(pool);
        tx = InstructorLock.readCommitted(transactions);
        var clock = new InstructorServiceScenarios.TestClock();
        var profiles = new InstructorProfiles(jdbc, InstructorServiceScenarios.CATALOG, transactions);
        var schedules = new InstructorSchedules(jdbc, InstructorServiceScenarios.POLICY, clock, profiles, transactions);
        var requests = new BookingRequests(jdbc, InstructorServiceScenarios.POLICY, clock, InstructorServiceScenarios.CATALOG, profiles, schedules, transactions);
        real = new BookingResponses(jdbc, InstructorServiceScenarios.POLICY, schedules, requests, transactions);
        for (int i = 0; i < REQUESTS; i++) clients.add(user());
    }
    @AfterAll void stop() { if (pool != null) pool.close(); MySqlBookingInstructorIT.stop(); }

    long user() {
        long id = nextUser++;
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "u" + id + "@example.test").param("n", "사용자" + id).update();
        return id;
    }

    record Req(long id, long slot, long instructor, long client, LocalDateTime start, LocalDateTime end) {}

    /** 새 강사와 일부만 겹치는 대기 요청 20건. 같은 시작 시각도 섞인다. */
    List<Req> round(Random random) {
        long instructor = user();
        jdbc.sql("""
                INSERT INTO instructor_profiles(user_id,intro,main_topics,career_summary,base_sido,fee_type,contact_phone,contact_email)
                VALUES(:i,'소개','주제','경력','SEOUL','NEGOTIABLE','010-1234-5678','x@example.test')""").param("i", instructor).update();
        jdbc.sql("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(:i,:w,'06:00','22:00')")
                .param("i", instructor).param("w", DAY.getDayOfWeek().getValue()).update();
        var out = new ArrayList<Req>();
        for (long client : clients) {
            LocalDateTime s = DAY.atTime(8, 0).plusMinutes(30L * random.nextInt(20)), e = s.plusMinutes(30L * (2 + random.nextInt(4)));
            var k = new org.springframework.jdbc.support.GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,audience,expected_headcount,
                      sido,sigungu,address_detail,status,response_due_at) VALUES(:c,:i,'기관','담당','010-1111-2222','주제','대상',10,'SEOUL','중구','주소','PENDING',:due)""")
                    .param("c", client).param("i", instructor).param("due", InstructorServiceScenarios.TODAY.plusDays(2).atStartOfDay()).update(k, "id");
            long request = k.getKey().longValue();
            var k2 = new org.springframework.jdbc.support.GeneratedKeyHolder();
            jdbc.sql("INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at,status) VALUES(:r,:i,1,:s,:e,'OPEN')")
                    .param("r", request).param("i", instructor).param("s", s).param("e", e).update(k2, "id");
            out.add(new Req(request, k2.getKey().longValue(), instructor, client, s, e));
        }
        return out;
    }

    /** 테스트 전용 단순 수락. 성공이면 true. */
    boolean naiveAccept(Mode mode, Req r, int thinkMs) {
        return Boolean.TRUE.equals(tx.execute(st -> {
            if (mode == Mode.INSTRUCTOR_LOCK) InstructorLock.lock(jdbc, r.instructor());
            if (mode == Mode.NO_LOCK) {
                String now = jdbc.sql("SELECT status FROM booking_requests WHERE id = :id").param("id", r.id()).query(String.class).single();
                if (!"PENDING".equals(now)) return false;
            } else if (jdbc.sql("UPDATE booking_requests SET status = 'ACCEPTED', responded_at = NOW() WHERE id = :id AND status = 'PENDING'")
                    .param("id", r.id()).update() == 0) return false;
            long clash = jdbc.sql("""
                    SELECT COUNT(*) FROM bookings WHERE instructor_id = :i AND status <> 'CANCELLED' AND starts_at < :hi AND ends_at > :lo""")
                    .param("i", r.instructor()).param("lo", r.start().minus(BUFFER)).param("hi", r.end().plus(BUFFER)).query(Long.class).single();
            if (clash > 0) { st.setRollbackOnly(); return false; }
            if (thinkMs > 0) try { Thread.sleep(thinkMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            if (mode == Mode.NO_LOCK)
                jdbc.sql("UPDATE booking_requests SET status = 'ACCEPTED', responded_at = NOW() WHERE id = :id").param("id", r.id()).update();
            try {
                jdbc.sql("INSERT INTO bookings(request_id,slot_id,instructor_id,client_id,starts_at,ends_at,status,confirmed_at) VALUES(:r,:s,:i,:c,:a,:b,'CONFIRMED',NOW())")
                        .param("r", r.id()).param("s", r.slot()).param("i", r.instructor()).param("c", r.client())
                        .param("a", r.start()).param("b", r.end()).update();
            } catch (DuplicateKeyException sameStart) { st.setRollbackOnly(); return false; }
            return true;
        }));
    }

    boolean accept(Mode mode, Req r, int thinkMs) {
        if (mode != Mode.REAL) return naiveAccept(mode, r, thinkMs);
        try { real.accept(r.instructor(), r.id(), new BookingResponses.AcceptInput(r.slot())); return true; }
        catch (RuntimeException refused) { return false; }
    }

    record Row(Mode mode, int think, int accepted, int raw, int buffer, int roundsWithDouble, long medianMs, long maxMs, long startSpreadUs) {}

    /** 이 강사의 확정 쌍 중 시간이 겹치는 쌍(raw)과 이동 여유까지 겹치는 쌍(buffer, raw 포함). */
    BookingInvariants.Overlaps overlaps(long instructor) {
        var list = jdbc.sql("SELECT starts_at, ends_at FROM bookings WHERE instructor_id = :i AND status <> 'CANCELLED'").param("i", instructor)
                .query((rs, n) -> new TimeRange(rs.getObject(1, LocalDateTime.class), rs.getObject(2, LocalDateTime.class))).list();
        int raw = 0, wide = 0;
        for (int a = 0; a < list.size(); a++)
            for (int b = a + 1; b < list.size(); b++) {
                if (list.get(a).overlaps(list.get(b))) raw++;
                if (list.get(a).widen(BUFFER).overlaps(list.get(b))) wide++;
            }
        return new BookingInvariants.Overlaps(raw, wide);
    }

    Row run(Mode mode, int thinkMs, long seed) throws Exception {
        var random = new Random(seed);
        var executor = Executors.newFixedThreadPool(REQUESTS);
        int accepted = 0, raw = 0, buffer = 0, bad = 0;
        long[] times = new long[ROUNDS];
        long spread = 0;
        try {
            for (int round = 0; round < ROUNDS; round++) {
                var reqs = round(random);
                var barrier = new CyclicBarrier(REQUESTS);
                long[] started = new long[REQUESTS];
                var futures = new ArrayList<Future<Boolean>>();
                for (int i = 0; i < REQUESTS; i++) {
                    int n = i;
                    futures.add(executor.submit(() -> { barrier.await(); started[n] = System.nanoTime(); return accept(mode, reqs.get(n), thinkMs); }));
                }
                for (var f : futures) if (f.get(60, TimeUnit.SECONDS)) accepted++;
                long finished = System.nanoTime();
                long first = Arrays.stream(started).min().orElseThrow(), last = Arrays.stream(started).max().orElseThrow();
                spread = Math.max(spread, (last - first) / 1000);
                times[round] = (finished - first) / 1_000_000;
                var o = overlaps(reqs.getFirst().instructor());
                raw += o.raw();
                buffer += o.buffer();
                if (o.buffer() > 0) bad++;
            }
        } finally { executor.shutdownNow(); }
        Arrays.sort(times);
        return new Row(mode, thinkMs, accepted, raw, buffer, bad, times[ROUNDS / 2], times[ROUNDS - 1], spread);
    }

    @Test void compareLockingStrategiesUnderTheSameLoad() throws Exception {
        var rows = new ArrayList<Row>();
        for (int think : new int[] {0, 5})
            for (Mode mode : Mode.values()) rows.add(run(mode, think, 6_2030L + think));   // 같은 think 안에서는 같은 난수 → 같은 요청 배치
        System.out.println("[6b 비교] 강사 1명 × 대기 요청 20건 동시 수락 × " + ROUNDS + "라운드 (방식마다 새 강사, 같은 think 안에서는 같은 요청 배치)");
        System.out.println("[6b 비교] | 방식 | 생각 시간 | 확정 수 | 시간 겹침 쌍 | 이동 여유 침범 쌍(겹침 포함) | 이중 확정 난 라운드 | 라운드 시간 중앙값 ms | 최대 ms | 출발 간격 최대 µs |");
        for (Row r : rows)
            System.out.printf("[6b 비교] | %s | %dms | %d | %d | %d | %d/%d | %d | %d | %d |%n", r.mode().label, r.think(), r.accepted(), r.raw(), r.buffer(),
                    r.roundsWithDouble(), ROUNDS, r.medianMs(), r.maxMs(), r.startSpreadUs());
        for (Row r : rows) if (r.mode() == Mode.INSTRUCTOR_LOCK || r.mode() == Mode.REAL)
            assertEquals(List.of(0, 0, 0), List.of(r.raw(), r.buffer(), r.roundsWithDouble()), r.mode().label + " 은 이중 확정 0");
    }
}
