package kr.moimyeon.api;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import static kr.moimyeon.api.InstructorProfiles.bad;

/**
 * 강사 찾기 (요구서 5-2, 1단계 계획 7-1, 결정 013). 분야·출강 지역·날짜(와 시간대)로 거르고 강사 id 순으로 페이지를 나눈다.
 * <ul>
 *   <li>날짜 + 시간대: SQL 한 번(방식 A). 규칙 한 행이 시간대를 덮고, 외부 일정·확정 강의(±이동 여유)와 겹치는 행이 없을 것.
 *       규칙은 저장할 때 합쳐 두므로(결정 012 C) "한 행이 덮는다" = InstructorSchedule.check 와 같은 답.</li>
 *   <li>날짜만: 그 날 고를 수 있는 시간이 하나라도 있는 강사. SQL 로 그 요일 규칙이 있는 강사만 고른 뒤,
 *       한 묶음씩 일정을 읽어 InstructorSchedule 로 확인한다(달력과 같은 코드).</li>
 *   <li>날짜가 사전 일수 전이거나 공개 기간 뒤면 결과는 비어 있다.</li>
 * </ul>
 * 공개 정보만 돌려준다(연락처 없음, 결정 009).
 * 결정 021 L·M: 키워드(q)·직업·활동(jobs)·세부 분야(tags) 조건과 필터 목록(facets)을 더했다. 기존 조건과 AND.
 */
@Service
class InstructorSearch {
    static final int MAX_KEYWORD = 50, MAX_JOBS = 10, MAX_TAGS = 20, FACET_JOBS = 15, FACET_TAGS = 8;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private final JdbcClient jdbc;
    private final BookingPolicy policy;
    private final Clock clock;
    private final InstructorCatalog catalog;
    private final InstructorSchedules schedules;

    InstructorSearch(JdbcClient jdbc, BookingPolicy policy, Clock clock, InstructorCatalog catalog, InstructorSchedules schedules) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.clock = clock;
        this.catalog = catalog;
        this.schedules = schedules;
    }

    record Query(String field, String sido, String sigungu, LocalDate date, String start, String end, Long after,
                 /** 결정 021 L */ String q, List<String> jobs, List<String> tags) {
        /** 결정 021 전 조건만 쓰는 호출. */
        Query(String field, String sido, String sigungu, LocalDate date, String start, String end, Long after) {
            this(field, sido, sigungu, date, start, end, after, null, List.of(), List.of());
        }
        Query withAfter(Long next) { return new Query(field, sido, sigungu, date, start, end, next, q, jobs, tags); }
    }
    record Card(long userId, String name, List<InstructorProfiles.Field> fields, String mainTopics, String baseSido, String baseSidoName,
                String baseSigungu, List<InstructorProfiles.RegionView> regions, String feeType, Integer feeAmount,
                /** 날짜를 넣었을 때만: 그 날 고를 수 있는 시간 */ List<InstructorSchedules.Window> windows,
                /** 결정 021: 직업·활동(없으면 null), 세부 분야 태그(분야 목록 순서→태그 순, 중복 없음) */ String jobTitle, List<String> specialties) {}
    record JobCount(String name, long count) {}
    record TagCount(String tag, long count) {}
    record FieldTags(String code, String label, List<TagCount> tags) {}
    /** 검색 화면 체크박스 목록 (결정 021 M). */
    record Facets(List<JobCount> jobs, List<FieldTags> fields) {}
    record Page(List<Card> items, Long nextCursor, LocalDate date, Boolean dateBookable) {}

    Page search(Query q) {
        Valid v = validate(q);
        LocalDate today = LocalDate.now(clock);
        Boolean dateBookable = null;
        if (v.date != null) {
            dateBookable = !v.date.isBefore(today.plusDays(policy.minLeadDays())) && !v.date.isAfter(today.plusDays(policy.visibleDays() - 1L));
            if (!dateBookable) return new Page(List.of(), null, v.date, false);
        }
        int size = policy.pageSize();
        List<Long> ids;
        Long next;
        if (v.date != null && v.start != null) {
            ids = candidates(v, v.after, size + 1, true);
            next = ids.size() > size ? ids.get(size - 1) : null;
            if (ids.size() > size) ids = ids.subList(0, size);
        } else if (v.date != null) {
            var found = new ArrayList<Long>();
            long cursor = v.after;
            next = null;
            int batchSize = size * 2;
            while (true) {
                List<Long> batch = candidates(v, cursor, batchSize, false);
                var loaded = schedules.loadMany(batch, v.date, v.date);
                for (long id : batch) {
                    if (loaded.get(id).bookableWindows(v.date).isEmpty()) continue;
                    if (found.size() == size) { next = found.getLast(); break; }
                    found.add(id);
                }
                if (next != null || batch.size() < batchSize) break;
                cursor = batch.getLast();
            }
            ids = found;
        } else {
            ids = candidates(v, v.after, size + 1, false);
            next = ids.size() > size ? ids.get(size - 1) : null;
            if (ids.size() > size) ids = ids.subList(0, size);
        }
        return new Page(cards(ids, v.date), next, v.date, dateBookable);
    }

    /** 분야·지역(·날짜 조건) 을 만족하는 강사 id. id 오름차순, after 다음부터 limit 개. */
    private List<Long> candidates(Valid v, long after, int limit, boolean exactTime) {
        Sql sql = candidateSql(v, after, limit, exactTime);
        return jdbc.sql(sql.text()).params(sql.params()).query(Long.class).list();
    }

    record Sql(String text, Map<String, Object> params) {}

    /** 첫 페이지 후보 SQL. 테스트에서 실행 계획(EXPLAIN)을 보는 데만 쓴다. */
    Sql firstPageSql(Query q) {
        Valid v = validate(q);
        return candidateSql(v, v.after, policy.pageSize() + 1, v.date != null && v.start != null);
    }

    private Sql candidateSql(Valid v, long after, int limit, boolean exactTime) {
        var sql = new StringBuilder("SELECT p.user_id FROM instructor_profiles p WHERE p.user_id > :after");
        var params = new HashMap<String, Object>();
        params.put("after", after);
        if (v.field != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM instructor_fields f WHERE f.user_id = p.user_id AND f.field_code = :field)");
            params.put("field", v.field);
        }
        if (v.keyword != null) {
            // 대소문자를 DB 정렬 규칙과 상관없이 같게 본다(H2 는 구분, MySQL ai_ci 는 구분 안 함). '%…%' 라 인덱스는 쓰지 못한다(결정 021 한계).
            sql.append(" ").append("""
                     AND (LOWER(p.main_topics) LIKE :kw ESCAPE '!' OR LOWER(p.intro) LIKE :kw ESCAPE '!'
                          OR LOWER(p.career_summary) LIKE :kw ESCAPE '!' OR LOWER(p.job_title) LIKE :kw ESCAPE '!'
                          OR EXISTS (SELECT 1 FROM users u WHERE u.id = p.user_id AND LOWER(u.name) LIKE :kw ESCAPE '!')
                          OR EXISTS (SELECT 1 FROM instructor_specialties sk WHERE sk.user_id = p.user_id AND LOWER(sk.tag) LIKE :kw ESCAPE '!'))""");
            params.put("kw", "%" + likeEscape(v.keyword.toLowerCase(Locale.ROOT)) + "%");
        }
        if (!v.jobs.isEmpty()) {
            sql.append(" AND p.job_title IN (:jobs)");
            params.put("jobs", v.jobs);
        }
        if (!v.tags.isEmpty()) {
            sql.append(" AND EXISTS (SELECT 1 FROM instructor_specialties st WHERE st.user_id = p.user_id AND st.tag IN (:tags))");
            params.put("tags", v.tags);
        }
        if (v.sido != null) {
            // 시/군/구를 비우면 그 시/도의 어느 지역이든, 넣으면 그 시/군/구 또는 시/도 전체('*')로 출강하는 강사
            sql.append(" AND EXISTS (SELECT 1 FROM instructor_regions r WHERE r.user_id = p.user_id AND r.sido = :sido");
            if (v.sigungu != null) { sql.append(" AND (r.sigungu = '*' OR r.sigungu = :sigungu)"); params.put("sigungu", v.sigungu); }
            sql.append(")");
            params.put("sido", v.sido);
        }
        if (v.date != null) {
            params.put("weekday", v.date.getDayOfWeek().getValue());
            if (exactTime) {
                LocalDateTime s = v.date.atTime(v.start), e = v.date.atTime(v.end);
                Duration buffer = policy.travelBuffer();
                sql.append(" ").append("""
                         AND EXISTS (SELECT 1 FROM availability_rules a WHERE a.user_id = p.user_id AND a.weekday = :weekday
                                     AND a.start_time <= :startTime AND a.end_time >= :endTime)
                         AND NOT EXISTS (SELECT 1 FROM schedule_blocks b WHERE b.user_id = p.user_id AND (
                                (b.kind = 'EXTERNAL_LECTURE' AND b.starts_at < :endWide AND b.ends_at > :startWide)
                             OR (b.kind = 'PERSONAL' AND b.starts_at < :endAt AND b.ends_at > :startAt)))
                         AND NOT EXISTS (SELECT 1 FROM bookings k WHERE k.instructor_id = p.user_id
                                AND k.status IN ('CONFIRMED','COMPLETED') AND k.starts_at < :endWide AND k.ends_at > :startWide)""");
                params.put("startTime", v.start); params.put("endTime", v.end);
                params.put("startAt", s); params.put("endAt", e);
                params.put("startWide", s.minus(buffer)); params.put("endWide", e.plus(buffer));
            } else {
                sql.append(" AND EXISTS (SELECT 1 FROM availability_rules a WHERE a.user_id = p.user_id AND a.weekday = :weekday)");
            }
        }
        sql.append(" ORDER BY p.user_id LIMIT :limit");
        params.put("limit", limit);
        return new Sql(sql.toString(), params);
    }

    /** 카드 정보는 묶음으로 읽는다(프로필·분야·지역 각 1쿼리, 날짜가 있으면 일정 3쿼리). */
    private List<Card> cards(List<Long> ids, LocalDate date) {
        if (ids.isEmpty()) return List.of();
        var fields = new HashMap<Long, Set<String>>();
        jdbc.sql("SELECT user_id, field_code FROM instructor_fields WHERE user_id IN (:ids)").param("ids", ids)
                .query(rs -> { fields.computeIfAbsent(rs.getLong(1), k -> new HashSet<>()).add(rs.getString(2)); });
        var regions = new HashMap<Long, List<InstructorProfiles.RegionView>>();
        jdbc.sql("SELECT user_id, sido, sigungu FROM instructor_regions WHERE user_id IN (:ids) ORDER BY user_id, sido, sigungu").param("ids", ids)
                .query(rs -> { regions.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(
                        new InstructorProfiles.RegionView(rs.getString(2), catalog.sidoLabel(rs.getString(2)), rs.getString(3))); });
        var specialties = new HashMap<Long, List<InstructorProfiles.SpecialtyInput>>();
        jdbc.sql("SELECT user_id, field_code, tag FROM instructor_specialties WHERE user_id IN (:ids)").param("ids", ids)
                .query(rs -> { specialties.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                        .add(new InstructorProfiles.SpecialtyInput(rs.getString(2), rs.getString(3))); });
        Map<Long, InstructorSchedule> loaded = date == null ? Map.of() : schedules.loadMany(ids, date, date);
        var byId = new HashMap<Long, Card>();
        jdbc.sql("""
                SELECT p.user_id, u.name, p.main_topics, p.base_sido, p.base_sigungu, p.fee_type, p.fee_amount, p.job_title
                FROM instructor_profiles p JOIN users u ON u.id = p.user_id WHERE p.user_id IN (:ids)""").param("ids", ids)
                .query(rs -> {
                    long id = rs.getLong("user_id");
                    var codes = fields.getOrDefault(id, Set.of());
                    byId.put(id, new Card(id, rs.getString("name"),
                            catalog.fields().stream().filter(codes::contains).map(c -> new InstructorProfiles.Field(c, catalog.fieldLabel(c))).toList(),
                            rs.getString("main_topics"), rs.getString("base_sido"), catalog.sidoLabel(rs.getString("base_sido")),
                            rs.getString("base_sigungu"), regions.getOrDefault(id, List.of()), rs.getString("fee_type"),
                            (Integer) rs.getObject("fee_amount", Integer.class),
                            date == null ? null : loaded.get(id).bookableWindows(date).stream().map(InstructorSchedules::window).toList(),
                            rs.getString("job_title"),
                            InstructorProfiles.sortSpecialties(catalog, specialties.getOrDefault(id, List.of())).stream()
                                    .map(InstructorProfiles.SpecialtyInput::tag).distinct().toList()));
                });
        return ids.stream().map(byId::get).toList();
    }

    /** 직업·활동과 세부 분야 목록과 강사 수 (결정 021 M). 정렬은 강사 수 많은 순 → 이름 순(DB 정렬 규칙과 상관없이 Java 에서). */
    Facets facets() {
        var jobs = jdbc.sql("SELECT job_title, COUNT(*) FROM instructor_profiles WHERE job_title IS NOT NULL GROUP BY job_title")
                .query((rs, n) -> new JobCount(rs.getString(1), rs.getLong(2))).list().stream()
                .sorted(Comparator.comparingLong(JobCount::count).reversed().thenComparing(JobCount::name))
                .limit(FACET_JOBS).toList();
        var byField = new HashMap<String, List<TagCount>>();
        jdbc.sql("SELECT field_code, tag, COUNT(*) FROM instructor_specialties GROUP BY field_code, tag")
                .query(rs -> { byField.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new TagCount(rs.getString(2), rs.getLong(3))); });
        var fields = catalog.fields().stream().filter(byField::containsKey)
                .map(code -> new FieldTags(code, catalog.fieldLabel(code), byField.get(code).stream()
                        .sorted(Comparator.comparingLong(TagCount::count).reversed().thenComparing(TagCount::tag))
                        .limit(FACET_TAGS).toList()))
                .toList();
        return new Facets(jobs, fields);
    }

    /** LIKE 의 특수문자를 글자 그대로 찾게 한다. 이스케이프 문자는 '!'(H2·MySQL 공통, 백슬래시 설정과 무관). */
    static String likeEscape(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private record Valid(String field, String sido, String sigungu, LocalDate date, LocalTime start, LocalTime end, long after,
                         String keyword, List<String> jobs, List<String> tags) {}

    private Valid validate(Query q) {
        String field = blank(q.field()) ? null : q.field().strip();
        if (field != null && !catalog.knownField(field)) throw bad("알 수 없는 강의 분야입니다: " + field);
        String sido = blank(q.sido()) ? null : q.sido().strip();
        if (sido != null && !catalog.knownSido(sido)) throw bad("시/도를 목록에서 고르세요.");
        String sigungu = blank(q.sigungu()) ? null : q.sigungu().strip();
        if (sigungu != null && sido == null) throw bad("시/군/구를 고르려면 시/도를 먼저 고르세요.");
        if (sigungu != null && sigungu.length() > 30) throw bad("시/군/구는 30자까지 입력할 수 있습니다.");
        boolean hasStart = !blank(q.start()), hasEnd = !blank(q.end());
        if (hasStart != hasEnd) throw bad("시작·종료 시각을 함께 입력하세요.");
        if (hasStart && q.date() == null) throw bad("시간대를 고르려면 날짜를 먼저 고르세요.");
        LocalTime start = hasStart ? time(q.start()) : null, end = hasEnd ? time(q.end()) : null;
        if (start != null && !end.isAfter(start)) throw bad("같은 날의 시작·종료 시각을 순서대로 입력하세요.");
        long after = q.after() == null ? 0 : q.after();
        if (after < 0) throw bad("페이지 위치를 확인하세요.");
        String keyword = blank(q.q()) ? null : q.q().strip();
        if (keyword != null && keyword.length() > MAX_KEYWORD) throw bad("검색어는 " + MAX_KEYWORD + "자까지 입력할 수 있습니다.");
        var jobs = words(q.jobs(), MAX_JOBS, InstructorProfiles.MAX_JOB, "직업·활동");
        var tags = words(q.tags(), MAX_TAGS, InstructorProfiles.MAX_TAG, "세부 분야");
        return new Valid(field, sido, sigungu, q.date(), start, end, after, keyword, jobs, tags);
    }

    /** 빈 값은 빼고 앞뒤 공백을 지운 뒤 중복을 없앤다. 개수·길이를 넘으면 400. */
    private static List<String> words(List<String> values, int maxCount, int maxLength, String label) {
        var out = new LinkedHashSet<String>();
        for (String value : values == null ? List.<String>of() : values) {
            if (blank(value)) continue;
            String v = value.strip();
            if (v.length() > maxLength) throw bad(label + "는 " + maxLength + "자까지 입력할 수 있습니다.");
            out.add(v);
        }
        if (out.size() > maxCount) throw bad(label + "는 " + maxCount + "개까지 고를 수 있습니다.");
        return List.copyOf(out);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static LocalTime time(String value) {
        try { return LocalTime.parse(value.strip(), HH_MM); }
        catch (DateTimeParseException e) { throw bad("시각은 00:00~23:59 형식으로 입력하세요."); }
    }
}
