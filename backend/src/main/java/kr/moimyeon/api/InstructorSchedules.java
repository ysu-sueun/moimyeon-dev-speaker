package kr.moimyeon.api;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static kr.moimyeon.api.InstructorProfiles.bad;

/**
 * 강사 가능 시간(요일 규칙)·외부 일정 저장과 달력 조회 (요구서 5-3, 5-4, 6-1).
 * 쓰기는 모두 강사 행을 먼저 잠근다(결정 006). 확정 강의를 덮는 변경은 409(결정 007 D13).
 */
@Service
class InstructorSchedules {
    static final int MAX_RULES_PER_WEEKDAY = 10;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private final JdbcClient jdbc;
    private final BookingPolicy policy;
    private final Clock clock;
    private final InstructorProfiles profiles;
    private final TransactionTemplate tx;

    InstructorSchedules(JdbcClient jdbc, BookingPolicy policy, Clock clock, InstructorProfiles profiles,
                        PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.clock = clock;
        this.profiles = profiles;
        this.tx = InstructorLock.readCommitted(transactions);
    }

    record RuleInput(Integer weekday, String start, String end) {}
    record RuleView(int weekday, String start, String end) {}
    record BlockInput(String kind, LocalDateTime startsAt, LocalDateTime endsAt, String memo) {}
    record BlockView(long id, String kind, LocalDateTime startsAt, LocalDateTime endsAt, String memo) {}
    record BookingView(long id, LocalDateTime startsAt, LocalDateTime endsAt, String status) {}
    record Window(String start, String end) {}
    /** 409 본문의 conflicts 항목: 겹치는 확정 강의. */
    record ConflictItem(long bookingId, LocalDateTime startsAt, LocalDateTime endsAt, String reason) {}
    record PublicDay(LocalDate date, boolean available, List<Window> windows) {}
    record PublicCalendar(LocalDate firstBookableDate, LocalDate lastVisibleDate, List<PublicDay> days) {}
    record OwnDay(LocalDate date, boolean bookable, List<Window> rules, List<Window> open) {}
    record OwnCalendar(LocalDate from, LocalDate to, LocalDate firstBookableDate, LocalDate lastVisibleDate,
                       List<RuleView> rules, List<BlockView> blocks, List<BookingView> bookings, List<OwnDay> days) {}

    // ---------- 요일 규칙 ----------

    List<RuleView> rules(long instructor) {
        return loadRules(instructor).stream().map(InstructorSchedules::view).toList();
    }

    /** 요일 규칙을 통째로 바꾼다. 맞닿은 구간은 합치고, 겹치면 400, 앞으로의 확정 강의가 규칙 밖으로 나가면 409. */
    List<RuleView> replaceRules(long instructor, List<RuleInput> input) {
        List<InstructorSchedule.Rule> parsed = parseRules(input);
        InstructorSchedule.overlapping(parsed).ifPresent(pair -> {
            throw bad("같은 요일에 겹치는 시간이 있습니다: " + weekdayName(pair.get(0).weekday()) + " "
                    + text(pair.get(0)) + ", " + text(pair.get(1)));
        });
        List<InstructorSchedule.Rule> merged = InstructorSchedule.merge(parsed);
        var perDay = new HashMap<Integer, Integer>();
        for (var r : merged) if (perDay.merge(r.weekday(), 1, Integer::sum) > MAX_RULES_PER_WEEKDAY)
            throw bad("한 요일에 가능 시간은 " + MAX_RULES_PER_WEEKDAY + "개까지 등록할 수 있습니다.");
        tx.executeWithoutResult(status -> {
            InstructorLock.lock(jdbc, instructor);
            requireProfile(instructor);
            var check = new InstructorSchedule(merged, List.of(), Duration.ZERO, LocalDate.MIN, LocalDate.MAX);
            var outside = futureBookings(instructor).stream()
                    .filter(b -> check.ruleWindows(b.startsAt().toLocalDate()).stream()
                            .noneMatch(w -> w.contains(new TimeRange(b.startsAt(), b.endsAt()))))
                    .map(b -> new ConflictItem(b.id(), b.startsAt(), b.endsAt(), "확정된 강의가 가능 시간 밖으로 나갑니다"))
                    .toList();
            if (!outside.isEmpty()) throw new ApiErrors.Conflict("확정된 강의가 있는 시간은 가능 시간에서 뺄 수 없습니다.", outside);
            jdbc.sql("DELETE FROM availability_rules WHERE user_id = :u").param("u", instructor).update();
            for (var r : merged) jdbc.sql("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(:u,:w,:s,:e)")
                    .param("u", instructor).param("w", r.weekday()).param("s", r.start()).param("e", r.end()).update();
        });
        return rules(instructor);
    }

    // ---------- 외부 일정 ----------

    /** 외부 강의·개인 일정 등록. 확정 강의 자체와 겹치면 409(이동 여유 구간만 겹치는 것은 강사 판단에 맡긴다). */
    BlockView addBlock(long instructor, BlockInput input) {
        if (input == null) throw bad("입력값을 확인하세요.");
        BookingTypes.BlockKind kind;
        try { kind = BookingTypes.BlockKind.valueOf(input.kind() == null ? "" : input.kind()); }
        catch (IllegalArgumentException e) { throw bad("일정 종류를 고르세요."); }
        if (input.startsAt() == null || input.endsAt() == null || !input.endsAt().isAfter(input.startsAt()))
            throw bad("시작·종료 시각을 순서대로 입력하세요.");
        LocalDateTime start = input.startsAt().withNano(0), end = input.endsAt().withNano(0);
        if (!end.isAfter(LocalDateTime.now(clock))) throw bad("이미 지난 일정은 등록할 수 없습니다.");
        String memo = input.memo() == null || input.memo().isBlank() ? null : input.memo().strip();
        if (memo != null && memo.length() > 200) throw bad("메모는 200자까지 입력할 수 있습니다.");
        var range = new TimeRange(start, end);
        long id = tx.execute(status -> {
            InstructorLock.lock(jdbc, instructor);
            requireProfile(instructor);
            var hits = futureBookings(instructor).stream()
                    .filter(b -> new TimeRange(b.startsAt(), b.endsAt()).overlaps(range))
                    .map(b -> new ConflictItem(b.id(), b.startsAt(), b.endsAt(), "확정된 강의와 겹칩니다"))
                    .toList();
            if (!hits.isEmpty()) throw new ApiErrors.Conflict("확정된 강의와 겹치는 시간에는 일정을 넣을 수 없습니다.", hits);
            var keys = new GeneratedKeyHolder();
            jdbc.sql("INSERT INTO schedule_blocks(user_id,kind,starts_at,ends_at,memo) VALUES(:u,:k,:s,:e,:m)")
                    .param("u", instructor).param("k", kind.name()).param("s", start).param("e", end).param("m", memo)
                    .update(keys, "id");
            return keys.getKey().longValue();
        });
        return new BlockView(id, kind.name(), start, end, memo);
    }

    void deleteBlock(long instructor, long blockId) {
        tx.executeWithoutResult(status -> {
            InstructorLock.lock(jdbc, instructor);
            int deleted = jdbc.sql("DELETE FROM schedule_blocks WHERE id = :id AND user_id = :u")
                    .param("id", blockId).param("u", instructor).update();
            if (deleted == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "일정을 찾을 수 없습니다.");
        });
    }

    // ---------- 달력 ----------

    /** 섭외자용 달력: 날짜별 가능/불가와 고를 수 있는 시간만. 사유·일정 내용은 없다(결정 009 D8). */
    PublicCalendar publicCalendar(long instructor, LocalDate from, LocalDate to) {
        if (!profiles.exists(instructor)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "강사를 찾을 수 없습니다.");
        LocalDate today = LocalDate.now(clock);
        LocalDate last = today.plusDays(policy.visibleDays() - 1L);
        LocalDate start = from == null || from.isBefore(today) ? today : from;
        LocalDate end = to == null || to.isAfter(last) ? last : to;
        InstructorSchedule schedule = load(instructor, start, end);
        var days = new ArrayList<PublicDay>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            var windows = schedule.bookableWindows(d).stream().map(InstructorSchedules::window).toList();
            days.add(new PublicDay(d, !windows.isEmpty(), windows));
        }
        return new PublicCalendar(schedule.firstBookable(), schedule.lastVisible(), days);
    }

    /** 강사 본인 달력: 규칙, 외부 일정(메모 포함), 확정 강의, 날짜별 열린 시간. 기간은 최대 공개 기간 일수. */
    OwnCalendar ownCalendar(long instructor, LocalDate from, LocalDate to) {
        requireProfile(instructor);
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today : from;
        LocalDate end = to == null ? start.plusDays(27) : to;
        if (end.isBefore(start)) throw bad("조회 기간을 확인하세요.");
        if (start.plusDays(policy.visibleDays()).isBefore(end.plusDays(1))) throw bad("한 번에 " + policy.visibleDays() + "일까지 조회할 수 있습니다.");
        InstructorSchedule schedule = load(instructor, start, end);
        var lo = start.atStartOfDay(); var hi = end.plusDays(1).atStartOfDay();
        var days = new ArrayList<OwnDay>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            days.add(new OwnDay(d, schedule.bookableDate(d),
                    schedule.ruleWindows(d).stream().map(InstructorSchedules::window).toList(),
                    schedule.openWindows(d).stream().map(InstructorSchedules::window).toList()));
        }
        return new OwnCalendar(start, end, schedule.firstBookable(), schedule.lastVisible(), rules(instructor),
                blocks(instructor, lo, hi), bookings(instructor, lo, hi, false), days);
    }

    /** from~to(포함) 날짜를 계산하는 데 필요한 일정만 읽는다. 이동 여유만큼 앞뒤를 넓혀 읽는다. */
    InstructorSchedule load(long instructor, LocalDate from, LocalDate to) {
        LocalDateTime lo = from.atStartOfDay().minus(policy.travelBuffer());
        LocalDateTime hi = to.plusDays(1).atStartOfDay().plus(policy.travelBuffer());
        var busy = new ArrayList<InstructorSchedule.Busy>();
        for (BlockView b : blocks(instructor, lo, hi)) busy.add(new InstructorSchedule.Busy(
                InstructorSchedule.BusyKind.valueOf(b.kind()), new TimeRange(b.startsAt(), b.endsAt())));
        for (BookingView b : bookings(instructor, lo, hi, false)) busy.add(new InstructorSchedule.Busy(
                InstructorSchedule.BusyKind.BOOKING, new TimeRange(b.startsAt(), b.endsAt())));
        return InstructorSchedule.of(loadRules(instructor), busy, policy, LocalDate.now(clock));
    }

    /**
     * 여러 강사의 일정을 한 번에 읽는다(규칙·외부 일정·확정 강의 각 1쿼리). 검색 결과 한 묶음에 쓴다.
     * 강사마다 load() 를 부르는 것과 같은 결과다(테스트로 확인).
     */
    Map<Long, InstructorSchedule> loadMany(Collection<Long> instructors, LocalDate from, LocalDate to) {
        if (instructors.isEmpty()) return Map.of();
        LocalDateTime lo = from.atStartOfDay().minus(policy.travelBuffer());
        LocalDateTime hi = to.plusDays(1).atStartOfDay().plus(policy.travelBuffer());
        var rules = new HashMap<Long, List<InstructorSchedule.Rule>>();
        var busy = new HashMap<Long, List<InstructorSchedule.Busy>>();
        jdbc.sql("SELECT user_id, weekday, start_time, end_time FROM availability_rules WHERE user_id IN (:ids)")
                .param("ids", instructors).query(rs -> {
                    rules.computeIfAbsent(rs.getLong("user_id"), k -> new ArrayList<>()).add(new InstructorSchedule.Rule(rs.getInt("weekday"),
                            rs.getObject("start_time", LocalTime.class), rs.getObject("end_time", LocalTime.class)));
                });
        jdbc.sql("SELECT user_id, kind, starts_at, ends_at FROM schedule_blocks WHERE user_id IN (:ids) AND starts_at < :hi AND ends_at > :lo")
                .param("ids", instructors).param("lo", lo).param("hi", hi).query(rs -> {
                    busy.computeIfAbsent(rs.getLong("user_id"), k -> new ArrayList<>()).add(new InstructorSchedule.Busy(
                            InstructorSchedule.BusyKind.valueOf(rs.getString("kind")),
                            new TimeRange(rs.getObject("starts_at", LocalDateTime.class), rs.getObject("ends_at", LocalDateTime.class))));
                });
        jdbc.sql("""
                SELECT instructor_id, starts_at, ends_at FROM bookings
                WHERE instructor_id IN (:ids) AND status IN ('CONFIRMED','COMPLETED') AND starts_at < :hi AND ends_at > :lo""")
                .param("ids", instructors).param("lo", lo).param("hi", hi).query(rs -> {
                    busy.computeIfAbsent(rs.getLong("instructor_id"), k -> new ArrayList<>()).add(new InstructorSchedule.Busy(
                            InstructorSchedule.BusyKind.BOOKING,
                            new TimeRange(rs.getObject("starts_at", LocalDateTime.class), rs.getObject("ends_at", LocalDateTime.class))));
                });
        LocalDate today = LocalDate.now(clock);
        var out = new LinkedHashMap<Long, InstructorSchedule>();
        for (long id : instructors) out.put(id, InstructorSchedule.of(rules.getOrDefault(id, List.of()), busy.getOrDefault(id, List.of()), policy, today));
        return out;
    }

    static Window window(TimeRange r) {
        // 규칙이 자정을 넘지 않으므로(결정 003) 구간은 모두 같은 날 00:00~23:59 안에 있다.
        return new Window(r.start().toLocalTime().format(HH_MM), r.end().toLocalTime().format(HH_MM));
    }

    // ---------- 읽기 도우미 ----------

    private void requireProfile(long instructor) {
        if (!profiles.exists(instructor)) throw new ResponseStatusException(HttpStatus.CONFLICT, "강사 프로필을 먼저 등록하세요.");
    }

    private List<InstructorSchedule.Rule> loadRules(long instructor) {
        return jdbc.sql("SELECT weekday, start_time, end_time FROM availability_rules WHERE user_id = :u ORDER BY weekday, start_time")
                .param("u", instructor).query((rs, row) -> new InstructorSchedule.Rule(rs.getInt("weekday"),
                        rs.getObject("start_time", LocalTime.class), rs.getObject("end_time", LocalTime.class))).list();
    }

    private List<BlockView> blocks(long instructor, LocalDateTime lo, LocalDateTime hi) {
        return jdbc.sql("""
                SELECT id, kind, starts_at, ends_at, memo FROM schedule_blocks
                WHERE user_id = :u AND starts_at < :hi AND ends_at > :lo ORDER BY starts_at, id""")
                .param("u", instructor).param("lo", lo).param("hi", hi)
                .query((rs, row) -> new BlockView(rs.getLong("id"), rs.getString("kind"),
                        rs.getObject("starts_at", LocalDateTime.class), rs.getObject("ends_at", LocalDateTime.class), rs.getString("memo")))
                .list();
    }

    /** 일정을 막는 확정 강의(CONFIRMED, COMPLETED). CANCELLED 는 막지 않는다. */
    private List<BookingView> bookings(long instructor, LocalDateTime lo, LocalDateTime hi, boolean confirmedOnly) {
        return jdbc.sql("""
                SELECT id, starts_at, ends_at, status FROM bookings
                WHERE instructor_id = :u AND status IN (:statuses) AND starts_at < :hi AND ends_at > :lo ORDER BY starts_at, id""")
                .param("u", instructor).param("lo", lo).param("hi", hi)
                .param("statuses", confirmedOnly ? List.of("CONFIRMED") : List.of("CONFIRMED", "COMPLETED"))
                .query((rs, row) -> new BookingView(rs.getLong("id"), rs.getObject("starts_at", LocalDateTime.class),
                        rs.getObject("ends_at", LocalDateTime.class), rs.getString("status")))
                .list();
    }

    /** 지금 이후에 끝나는 확정 강의. 잠금 안에서 부른다. */
    private List<BookingView> futureBookings(long instructor) {
        return bookings(instructor, LocalDateTime.now(clock), LocalDateTime.of(9999, 1, 1, 0, 0), true);
    }

    private static List<InstructorSchedule.Rule> parseRules(List<RuleInput> input) {
        if (input == null) throw bad("가능 시간 목록을 보내 주세요.");
        var out = new ArrayList<InstructorSchedule.Rule>();
        for (RuleInput r : input) {
            if (r == null || r.weekday() == null || r.weekday() < 1 || r.weekday() > 7) throw bad("요일을 확인하세요.");
            LocalTime s = time(r.start()), e = time(r.end());
            if (!e.isAfter(s)) throw bad("같은 날의 시작·종료 시각을 순서대로 입력하세요. 자정을 넘는 시간은 등록할 수 없습니다.");
            out.add(new InstructorSchedule.Rule(r.weekday(), s, e));
        }
        return out;
    }

    private static LocalTime time(String value) {
        try { return LocalTime.parse(value == null ? "" : value, HH_MM); }
        catch (DateTimeParseException e) { throw bad("시각은 00:00~23:59 형식으로 입력하세요."); }
    }

    private static RuleView view(InstructorSchedule.Rule r) {
        return new RuleView(r.weekday(), r.start().format(HH_MM), r.end().format(HH_MM));
    }


    private static String text(InstructorSchedule.Rule r) { return r.start().format(HH_MM) + "~" + r.end().format(HH_MM); }

    private static String weekdayName(int weekday) { return "월화수목금토일".substring(weekday - 1, weekday) + "요일"; }
}
