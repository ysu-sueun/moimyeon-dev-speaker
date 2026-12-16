package kr.moimyeon.api;

import java.sql.*;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 4b: 강사 1,000명 규모에서 검색 결과가 강사별 계산(InstructorSchedule)과 같은지 확인하고, 응답 시간과 실행 계획을 잰다(측정값은 기준 없이 출력만).
 * 최종 측정은 8단계 시드로 다시 한다(1단계 계획 7-1).
 * 데이터는 고정 시드 난수로 만든 1,000명을 SQL 로 바로 넣는다. 규칙은 저장 API 와 같게 서로 떨어진 구간만 넣는다(결정 012 C).
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요)
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MySqlBookingSearchLoadIT {
    static final int INSTRUCTORS = 1000;
    static final LocalDate TODAY = InstructorServiceScenarios.TODAY;
    final MySqlBookingInstructorIT schema = new MySqlBookingInstructorIT();
    DataSource ds;
    JdbcClient jdbc;
    InstructorSearch search;
    InstructorSchedules schedules;
    final List<Long> ids = new ArrayList<>();
    final Map<Long, Set<String>> fieldsOf = new HashMap<>();
    final Map<Long, Map<String, Set<String>>> regionsOf = new HashMap<>();

    @BeforeAll void seed() throws SQLException {
        MySqlBookingInstructorIT.start();
        schema.freshDatabase();
        // 시간을 재므로 실제 앱처럼 연결 풀(Hikari, Spring Boot 기본)을 쓴다. DriverManagerDataSource 는 쿼리마다 새로 연결해 시간이 부풀려진다.
        var pool = new com.zaxxer.hikari.HikariDataSource();
        pool.setJdbcUrl(MySqlBookingInstructorIT.MYSQL.getJdbcUrl() + "?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true");
        pool.setUsername(MySqlBookingInstructorIT.MYSQL.getUsername());
        pool.setPassword(MySqlBookingInstructorIT.MYSQL.getPassword());
        ds = pool;
        jdbc = JdbcClient.create(ds);
        var clock = Clock.fixed(TODAY.atTime(9, 0).atZone(InstructorServiceScenarios.SEOUL).toInstant(), InstructorServiceScenarios.SEOUL);
        var tx = new DataSourceTransactionManager(ds);
        var profiles = new InstructorProfiles(jdbc, InstructorServiceScenarios.CATALOG, tx);
        schedules = new InstructorSchedules(jdbc, InstructorServiceScenarios.POLICY, clock, profiles, tx);
        search = new InstructorSearch(jdbc, InstructorServiceScenarios.POLICY, clock, InstructorServiceScenarios.CATALOG, schedules);
        long started = System.nanoTime();
        var random = new Random(1_000_2030);
        var fieldCodes = InstructorServiceScenarios.CATALOG.fields();
        var sidoCodes = InstructorServiceScenarios.CATALOG.sido();
        var sigungus = List.of("중구", "남구", "북구", "수원시", "성남시", "해운대구");
        int rules = 0, blocks = 0, bookings = 0;
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try (var u = c.prepareStatement("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(?,?,'test-only',?,'010-0000-0000',?)");
                 var p = c.prepareStatement("INSERT INTO instructor_profiles(user_id,intro,main_topics,career_summary,base_sido,fee_type,fee_amount,contact_phone,contact_email) VALUES(?,'소개','주제','경력',?,'NEGOTIABLE',NULL,'010-1234-5678','x@example.test')");
                 var f = c.prepareStatement("INSERT INTO instructor_fields(user_id,field_code) VALUES(?,?)");
                 var r = c.prepareStatement("INSERT INTO instructor_regions(user_id,sido,sigungu) VALUES(?,?,?)");
                 var a = c.prepareStatement("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(?,?,?,?)");
                 var b = c.prepareStatement("INSERT INTO schedule_blocks(user_id,kind,starts_at,ends_at) VALUES(?,?,?,?)")) {
                u.setLong(1, 1); u.setString(2, "client@example.test"); u.setString(3, "섭외자"); u.setString(4, "USER"); u.executeUpdate();
                for (int i = 0; i < INSTRUCTORS; i++) {
                    long id = 1001 + i;
                    ids.add(id);
                    u.setLong(1, id); u.setString(2, "i" + id + "@example.test"); u.setString(3, "강사" + id); u.setString(4, "HOST"); u.addBatch();
                    String base = sidoCodes.get(random.nextInt(sidoCodes.size()));
                    p.setLong(1, id); p.setString(2, base); p.addBatch();
                    var fs = new TreeSet<String>();
                    for (int k = 0, n = 1 + random.nextInt(3); k < n; k++) fs.add(fieldCodes.get(random.nextInt(fieldCodes.size())));
                    fieldsOf.put(id, fs);
                    for (String code : fs) { f.setLong(1, id); f.setString(2, code); f.addBatch(); }
                    var rs = new TreeMap<String, Set<String>>();
                    for (int k = 0, n = 1 + random.nextInt(3); k < n; k++) {
                        String sido = k == 0 ? base : sidoCodes.get(random.nextInt(sidoCodes.size()));
                        rs.computeIfAbsent(sido, x -> new TreeSet<>()).add(random.nextInt(5) < 2 ? "*" : sigungus.get(random.nextInt(sigungus.size())));
                    }
                    rs.replaceAll((sido, set) -> set.contains("*") ? new TreeSet<>(Set.of("*")) : set);
                    regionsOf.put(id, rs);
                    for (var e : rs.entrySet()) for (String g : e.getValue()) { r.setLong(1, id); r.setString(2, e.getKey()); r.setString(3, g); r.addBatch(); }
                    for (int w = 1; w <= 7; w++) {
                        if (random.nextInt(10) < 4) continue;
                        int s = 7 + random.nextInt(5), e = s + 2 + random.nextInt(5);
                        a.setLong(1, id); a.setInt(2, w); a.setTime(3, Time.valueOf(LocalTime.of(s, 0))); a.setTime(4, Time.valueOf(LocalTime.of(e, random.nextBoolean() ? 0 : 30))); a.addBatch(); rules++;
                        if (random.nextBoolean() && e + 2 < 22) {
                            a.setLong(1, id); a.setInt(2, w); a.setTime(3, Time.valueOf(LocalTime.of(e + 1, 30))); a.setTime(4, Time.valueOf(LocalTime.of(Math.min(23, e + 3 + random.nextInt(4)), 0))); a.addBatch(); rules++;
                        }
                    }
                    for (int k = 0, n = random.nextInt(7); k < n; k++) {
                        LocalDateTime s = TODAY.plusDays(3 + random.nextInt(14)).atTime(7 + random.nextInt(13), random.nextBoolean() ? 0 : 30);
                        b.setLong(1, id); b.setString(2, random.nextBoolean() ? "PERSONAL" : "EXTERNAL_LECTURE");
                        b.setTimestamp(3, Timestamp.valueOf(s)); b.setTimestamp(4, Timestamp.valueOf(s.plusMinutes(30L * (1 + random.nextInt(8))))); b.addBatch(); blocks++;
                    }
                }
                u.executeBatch(); p.executeBatch(); f.executeBatch(); r.executeBatch(); a.executeBatch(); b.executeBatch();
            }
            // 확정 강의: 요청 → 선택된 희망 일정 → 확정 (외래 키 순서). 같은 강사·같은 시작은 넣지 않는다.
            try (var q = c.prepareStatement("""
                    INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,audience,
                      expected_headcount,sido,sigungu,address_detail,status,response_due_at)
                    VALUES(1,?,'기관','담당','010-1111-2222','주제','전 직원',30,'SEOUL','중구','상세','ACCEPTED',?)""", Statement.RETURN_GENERATED_KEYS);
                 var sl = c.prepareStatement("INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at,status) VALUES(?,?,1,?,?,'SELECTED')", Statement.RETURN_GENERATED_KEYS);
                 var bk = c.prepareStatement("INSERT INTO bookings(request_id,slot_id,instructor_id,client_id,starts_at,ends_at,status,confirmed_at) VALUES(?,?,?,1,?,?,'CONFIRMED',?)")) {
                for (long id : ids) {
                    var starts = new HashSet<LocalDateTime>();
                    for (int k = 0, n = random.nextInt(4); k < n; k++) {
                        LocalDateTime s = TODAY.plusDays(3 + random.nextInt(14)).atTime(8 + random.nextInt(10), random.nextBoolean() ? 0 : 30);
                        if (!starts.add(s)) continue;
                        LocalDateTime e = s.plusMinutes(60L * (1 + random.nextInt(3)));
                        q.setLong(1, id); q.setTimestamp(2, Timestamp.valueOf(s.minusDays(1))); q.executeUpdate();
                        long request = key(q);
                        sl.setLong(1, request); sl.setLong(2, id); sl.setTimestamp(3, Timestamp.valueOf(s)); sl.setTimestamp(4, Timestamp.valueOf(e)); sl.executeUpdate();
                        bk.setLong(1, request); bk.setLong(2, key(sl)); bk.setLong(3, id); bk.setTimestamp(4, Timestamp.valueOf(s)); bk.setTimestamp(5, Timestamp.valueOf(e));
                        bk.setTimestamp(6, Timestamp.valueOf(TODAY.atTime(9, 0))); bk.addBatch(); bookings++;
                    }
                }
                bk.executeBatch();
            }
            c.commit();
        }
        // 결정 021 L: 직업·활동과 분야마다 세부 분야 0~2개를 넣어 키워드·직업·세부 분야 검색도 잰다. 위 무작위 값과 섞이지 않게 따로 뽑는다.
        var extra = new Random(21_2030);
        var jobs = List.of("기업교육 강사", "IT 실무 전문가", "진로교육 강사", "스피치 코치", "조직문화 컨설턴트",
                "디지털 교육 강사", "재무 교육 강사", "심리교육 강사", "문화예술 강사", "마케팅 실무 전문가");
        var words = List.of("피드백", "코칭", "발표", "생성형 AI", "데이터 분석", "안전 문화", "면접", "재무설계", "스트레스 관리", "브랜딩");
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try (var j = c.prepareStatement("UPDATE instructor_profiles SET job_title = ? WHERE user_id = ?");
                 var t = c.prepareStatement("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(?,?,?)")) {
                for (long id : ids) {
                    j.setString(1, jobs.get(extra.nextInt(jobs.size()))); j.setLong(2, id); j.addBatch();
                    for (String code : fieldsOf.get(id)) {
                        var picked = new TreeSet<String>();
                        for (int k = 0, n = extra.nextInt(3); k < n; k++) picked.add(words.get(extra.nextInt(words.size())));
                        for (String w : picked) { t.setLong(1, id); t.setString(2, code); t.setString(3, w); t.addBatch(); }
                    }
                }
                j.executeBatch(); t.executeBatch();
            }
            c.commit();
        }
        try (var c = ds.getConnection(); var s = c.createStatement()) {
            for (String t : List.of("instructor_profiles", "instructor_fields", "instructor_regions", "availability_rules", "schedule_blocks", "bookings",
                    "instructor_specialties"))
                s.execute("ANALYZE TABLE " + t);
        }
        System.out.printf("[4b 부하] 강사 %d명, 요일 규칙 %d행, 외부·개인 일정 %d행, 확정 강의 %d행 넣음 (%d ms)%n",
                INSTRUCTORS, rules, blocks, bookings, (System.nanoTime() - started) / 1_000_000);
    }

    @AfterAll void stop() {
        if (ds instanceof AutoCloseable c) try { c.close(); } catch (Exception ignored) { }
        MySqlBookingInstructorIT.stop();
    }

    static long key(PreparedStatement s) throws SQLException {
        try (var k = s.getGeneratedKeys()) { k.next(); return k.getLong(1); }
    }

    /** 무작위 검색 40개: 모든 페이지를 넘겨 모은 결과 = 자바로 계산한 집합(분야·지역 + InstructorSchedule). */
    @Test void resultsMatchPerInstructorCalculationAtThousandInstructors() {
        var all = schedules.loadMany(ids, TODAY.plusDays(3), TODAY.plusDays(16));
        var random = new Random(40);
        var fieldCodes = InstructorServiceScenarios.CATALOG.fields();
        var sidoCodes = InstructorServiceScenarios.CATALOG.sido();
        int total = 0;
        for (int n = 0; n < 40; n++) {
            String field = random.nextInt(3) == 0 ? null : fieldCodes.get(random.nextInt(fieldCodes.size()));
            String sido = random.nextInt(3) == 0 ? null : sidoCodes.get(random.nextInt(sidoCodes.size()));
            String sigungu = sido != null && random.nextBoolean() ? List.of("중구", "수원시", "해운대구").get(random.nextInt(3)) : null;
            LocalDate date = random.nextInt(4) == 0 ? null : TODAY.plusDays(3 + random.nextInt(14));
            String start = null, end = null;
            if (date != null && random.nextBoolean()) {
                int a = 16 + random.nextInt(20);
                start = LocalTime.MIDNIGHT.plusMinutes(30L * a).toString();
                end = LocalTime.MIDNIGHT.plusMinutes(30L * (a + 1 + random.nextInt(6))).toString();
            }
            var q = new InstructorSearch.Query(field, sido, sigungu, date, start, end, null);
            final String s0 = start, e0 = end;
            var expected = ids.stream().filter(id -> field == null || fieldsOf.get(id).contains(field))
                    .filter(id -> sido == null || (regionsOf.get(id).containsKey(sido)
                            && (sigungu == null || regionsOf.get(id).get(sido).contains("*") || regionsOf.get(id).get(sido).contains(sigungu))))
                    .filter(id -> date == null || (s0 == null ? !all.get(id).bookableWindows(date).isEmpty()
                            : all.get(id).check(new TimeRange(date.atTime(LocalTime.parse(s0)), date.atTime(LocalTime.parse(e0)))).isEmpty()))
                    .toList();
            assertEquals(expected, InstructorSearchScenarios.allPages(search, q, InstructorServiceScenarios.POLICY.pageSize()), q.toString());
            total += expected.size();
        }
        System.out.printf("[4b 부하] 무작위 검색 40개 일치, 맞는 강사 합계 %d명%n", total);
        assertTrue(total > 500, "검사가 빈 결과만 비교하지 않았는지");
    }

    /** 첫 페이지 응답 시간(서비스 호출 전체: 후보 SQL + 카드 정보 + 날짜면 일정 계산). 기준 없이 측정만 한다. */
    @Test void measureFirstPageTimes() {
        LocalDate date = TODAY.plusDays(6);
        var cases = new LinkedHashMap<String, InstructorSearch.Query>();
        cases.put("조건 없음", new InstructorSearch.Query(null, null, null, null, null, null, null));
        cases.put("분야+시/도", new InstructorSearch.Query("LEADERSHIP", "SEOUL", null, null, null, null, null));
        cases.put("날짜만", new InstructorSearch.Query(null, null, null, date, null, null, null));
        cases.put("날짜+시간대", new InstructorSearch.Query(null, null, null, date, "10:00", "12:00", null));
        cases.put("분야+시/도+날짜+시간대", new InstructorSearch.Query("LEADERSHIP", "SEOUL", null, date, "10:00", "12:00", null));
        cases.put("날짜+시간대, 맞는 강사 적음(21:00~23:00)", new InstructorSearch.Query(null, null, null, date, "21:00", "23:00", null));
        // 결정 021 L: 키워드는 LIKE '%…%' 라 인덱스를 쓰지 못한다. 1,000명에서 얼마나 걸리는지 본다.
        cases.put("키워드(세부 분야 '생성형')", new InstructorSearch.Query(null, null, null, null, null, null, null, "생성형", List.of(), List.of()));
        cases.put("키워드, 맞는 강사 없음", new InstructorSearch.Query(null, null, null, null, null, null, null, "없는단어", List.of(), List.of()));
        cases.put("직업 2개+세부 분야", new InstructorSearch.Query(null, null, null, null, null, null, null, null,
                List.of("스피치 코치", "기업교육 강사"), List.of("피드백", "발표")));
        cases.put("키워드+날짜+시간대", new InstructorSearch.Query(null, null, null, date, "10:00", "12:00", null, "코칭", List.of(), List.of()));
        for (var e : cases.entrySet()) {
            for (int i = 0; i < 5; i++) search.search(e.getValue());
            long[] t = new long[30];
            int found = 0;
            for (int i = 0; i < t.length; i++) {
                long s = System.nanoTime();
                found = search.search(e.getValue()).items().size();
                t[i] = System.nanoTime() - s;
            }
            Arrays.sort(t);
            System.out.printf("[4b 부하] %-30s 첫 페이지 %2d명 · 중앙값 %.1f ms · 최대 %.1f ms (30회)%n",
                    e.getKey(), found, t[15] / 1e6, t[29] / 1e6);
        }
    }

    /**
     * 실행 계획(EXPLAIN ANALYZE, 트리)을 출력하고, 실제 테이블(p·f·r·b·k)을 통째로 읽는 단계가 없는지 확인한다.
     * MySQL 이 조건 결과를 임시 표(<subqueryN>)로 만들어 읽는 것은 허용한다(그 임시 표는 인덱스로 고른 행만 담는다).
     * 알려진 한계(결정 013 E, 승인): 분야·지역 없이 날짜·시간대로만 찾으면 availability_rules(a) 를 통째로 읽는다.
     * 1,000명에서 응답 1~5ms, 요일 인덱스를 넣어도 차이가 없어 지금은 인덱스를 넣지 않는다. 출력만 하고 8단계에서 다시 본다.
     */
    @Test void exactTimeSearchUsesIndexesOnly() {
        for (var q : List.of(new InstructorSearch.Query("LEADERSHIP", "SEOUL", null, TODAY.plusDays(6), "10:00", "12:00", null),
                             new InstructorSearch.Query(null, null, null, TODAY.plusDays(6), "10:00", "12:00", null))) {
            var sql = search.firstPageSql(q);
            String plan = String.join("\n", jdbc.sql("EXPLAIN ANALYZE " + sql.text()).params(sql.params()).query(String.class).list());
            System.out.println("[4b 부하] EXPLAIN ANALYZE " + q);
            plan.lines().forEach(l -> System.out.println("  " + l));
            for (String alias : List.of("p", "f", "r", "b", "k"))
                assertFalse(plan.contains("Table scan on " + alias + " "), alias + " 를 통째로 읽음");
            if (plan.contains("Table scan on a ")) System.out.println("  (알려진 한계: availability_rules 전체 읽기, 결정 013 E)");
        }
    }
}
