package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 4단계 서비스 시나리오. H2(InstructorServiceH2Test)와 실제 MySQL(MySqlBookingInstructorIT)에서 똑같이 돈다.
 * 시계는 2030-01-01(화) 09:00 서울로 고정. 사용자 1·2 = 강사 후보, 3 = 섭외자, 4 = 관리자.
 */
abstract class InstructorServiceScenarios {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final LocalDate TODAY = LocalDate.of(2030, 1, 1);
    static final LocalDate MON = LocalDate.of(2030, 1, 7), TUE = MON.plusDays(1);
    static final BookingPolicy POLICY = new BookingPolicy(Duration.ofHours(48), 3, Duration.ofMinutes(30), 3, 90, Duration.ofHours(1), 20);
    static final InstructorCatalog CATALOG = new InstructorCatalog(List.copyOf(new TreeSet<>(CatalogLabels.FIELDS.keySet())),
            List.copyOf(new TreeSet<>(CatalogLabels.SIDO.keySet())), 30);
    static final long ME = 1, OTHER = 2, CLIENT = 3, ADMIN = 4;

    static final class TestClock extends Clock {
        volatile Instant instant = TODAY.atTime(9, 0).atZone(SEOUL).toInstant();
        @Override public ZoneId getZone() { return SEOUL; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant, zone); }
        @Override public Instant instant() { return instant; }
    }

    /** 매 테스트마다 빈 스키마를 만든 DataSource. */
    abstract DataSource freshDatabase();

    DataSource ds;
    JdbcClient jdbc;
    TestClock clock;
    DataSourceTransactionManager transactions;
    InstructorProfiles profiles;
    InstructorSchedules schedules;

    @BeforeEach void setUp() {
        ds = freshDatabase();
        jdbc = JdbcClient.create(ds);
        clock = new TestClock();
        transactions = new DataSourceTransactionManager(ds);
        profiles = new InstructorProfiles(jdbc, CATALOG, transactions);
        schedules = new InstructorSchedules(jdbc, POLICY, clock, profiles, transactions);
        String[] roles = {"USER", "USER", "USER", "ADMIN"};
        for (int i = 0; i < roles.length; i++) jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000',:r)")
                .param("id", i + 1).param("e", "u" + (i + 1) + "@example.test").param("n", "사용자" + (i + 1)).param("r", roles[i]).update();
    }

    // ---------- 도우미 ----------

    static InstructorProfiles.Input input() {
        return new InstructorProfiles.Input("  산업안전 강의 15년  ", List.of("INDUSTRIAL_SAFETY", "LEADERSHIP"), "중대재해 예방", "공공기관 200회",
                "SEOUL", "중구", List.of(new InstructorProfiles.Region("SEOUL", null), new InstructorProfiles.Region("GYEONGGI", "성남시")),
                "HOURLY", 300000, "010-1234-5678", "teacher@example.test",
                "산업안전 강사", null, List.of());   // 결정 021: 직업·활동 필수, 출강 사례·세부 분야는 선택
    }
    static InstructorProfiles.Input with(java.util.function.UnaryOperator<InstructorProfiles.Input> change) { return change.apply(input()); }
    static InstructorProfiles.Input copy(InstructorProfiles.Input i, List<String> fields, List<InstructorProfiles.Region> regions,
                                         String sido, String feeType, Integer fee, String email, String intro) {
        return new InstructorProfiles.Input(intro, fields, i.mainTopics(), i.careerSummary(), sido, i.baseSigungu(), regions,
                feeType, fee, i.contactPhone(), email, i.jobTitle(), i.lectureHistory(), i.specialties());
    }

    static InstructorSchedules.RuleInput rule(int weekday, String start, String end) { return new InstructorSchedules.RuleInput(weekday, start, end); }

    static int status(Runnable action) {
        try { action.run(); return 200; }
        catch (ResponseStatusException e) { return e.getStatusCode().value(); }
        catch (ApiErrors.Conflict e) { return 409; }
    }
    static ApiErrors.Conflict conflict(Runnable action) { return assertThrows(ApiErrors.Conflict.class, action::run); }

    void becomeInstructor(long user) {
        profiles.save(user, input());
    }

    /** 수락 흐름(6단계)이 아직 없으므로 확정 강의는 요청·희망 일정·확정 행을 직접 넣어 만든다. */
    long booking(long instructor, LocalDateTime start, LocalDateTime end, String status) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,audience,
                  expected_headcount,sido,sigungu,address_detail,status,response_due_at)
                VALUES(:c,:i,'기관','담당','010-1111-2222','주제','전 직원',30,'SEOUL','중구','상세','ACCEPTED',:due)""")
                .param("c", CLIENT).param("i", instructor).param("due", start.minusDays(1)).update(keys, "id");
        long request = keys.getKey().longValue();
        jdbc.sql("INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at,status) VALUES(:r,:i,1,:s,:e,'SELECTED')")
                .param("r", request).param("i", instructor).param("s", start).param("e", end).update(keys = new GeneratedKeyHolder(), "id");
        long slot = keys.getKey().longValue();
        jdbc.sql("INSERT INTO bookings(request_id,slot_id,instructor_id,client_id,starts_at,ends_at,status,confirmed_at) VALUES(:r,:s,:i,:c,:a,:b,:st,:now)")
                .param("r", request).param("s", slot).param("i", instructor).param("c", CLIENT).param("a", start).param("b", end)
                .param("st", status).param("now", TODAY.atTime(9, 0)).update(keys = new GeneratedKeyHolder(), "id");
        return keys.getKey().longValue();
    }

    long count(String table, long user) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE user_id = :u").param("u", user).query(Long.class).single();
    }
    String role(long user) { return jdbc.sql("SELECT role FROM users WHERE id = :u").param("u", user).query(String.class).single(); }

    // ---------- 프로필 (요구서 5-1, 결정 011) ----------

    @Test void savingProfileMakesHostAndNormalizesRegions() {
        var saved = profiles.save(ME, with(i -> copy(i, List.of("LEADERSHIP", "INDUSTRIAL_SAFETY", "LEADERSHIP"),
                List.of(new InstructorProfiles.Region("SEOUL", "*"), new InstructorProfiles.Region("SEOUL", "강남구"),
                        new InstructorProfiles.Region("GYEONGGI", " 성남시 "), new InstructorProfiles.Region("GYEONGGI", "성남시")),
                i.baseSido(), i.feeType(), i.feeAmount(), i.contactEmail(), i.intro())));
        assertEquals("HOST", role(ME));
        assertEquals("산업안전 강의 15년", saved.intro(), "앞뒤 공백 제거");
        assertEquals(List.of("INDUSTRIAL_SAFETY", "LEADERSHIP"), saved.fields().stream().map(InstructorProfiles.Field::code).toList(), "중복 제거, 설정 목록 순서");
        assertEquals("산업안전", saved.fields().getFirst().label());
        assertEquals(List.of(new InstructorProfiles.RegionView("GYEONGGI", "경기도", "성남시"), new InstructorProfiles.RegionView("SEOUL", "서울특별시", "*")),
                saved.regions(), "같은 시/도에 전체(*)가 있으면 시/군/구는 뺌");
        assertEquals("서울특별시", saved.baseSidoName());
        assertEquals(new InstructorProfiles.Contact("010-1234-5678", "teacher@example.test"), saved.contact());
    }

    @Test void resavingReplacesFieldsRegionsAndFee() {
        becomeInstructor(ME);
        var saved = profiles.save(ME, with(i -> copy(i, List.of("PRIVACY"), List.of(new InstructorProfiles.Region("BUSAN", "")),
                "BUSAN", "NEGOTIABLE", null, i.contactEmail(), "새 소개")));
        assertEquals(List.of("PRIVACY"), saved.fields().stream().map(InstructorProfiles.Field::code).toList());
        assertEquals(List.of(new InstructorProfiles.RegionView("BUSAN", "부산광역시", "*")), saved.regions());
        assertEquals("NEGOTIABLE", saved.feeType());
        assertNull(saved.feeAmount());
        assertEquals(1, count("instructor_fields", ME));
        assertEquals(1, count("instructor_profiles", ME));
    }

    @Test void publicProfileCarriesNoContact() {
        becomeInstructor(ME);
        var view = profiles.publicView(ME).orElseThrow();
        assertTrue(Arrays.stream(InstructorProfiles.Public.class.getRecordComponents())
                .noneMatch(c -> c.getName().toLowerCase(Locale.ROOT).contains("contact") || c.getName().contains("phone") || c.getName().contains("email")),
                "공개 레코드에는 연락처 필드가 아예 없다(결정 009)");
        assertFalse(view.toString().contains("010-1234-5678"));
        assertFalse(view.toString().contains("teacher@example.test"));
        assertTrue(profiles.publicView(CLIENT).isEmpty(), "프로필 없는 사용자는 공개 조회 대상이 아님");
    }

    @Test void invalidProfileInputIsRejectedWithoutWriting() {
        var many = new ArrayList<InstructorProfiles.Region>();
        for (int k = 0; k < 31; k++) many.add(new InstructorProfiles.Region("GYEONGGI", "시" + k));
        Map<String, InstructorProfiles.Input> cases = new LinkedHashMap<>();
        var base = input();
        cases.put("알 수 없는 분야", copy(base, List.of("COOKING"), base.regions(), base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), base.intro()));
        cases.put("분야 없음", copy(base, List.of(), base.regions(), base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), base.intro()));
        cases.put("모르는 시/도", copy(base, base.fields(), base.regions(), "서울", base.feeType(), base.feeAmount(), base.contactEmail(), base.intro()));
        cases.put("출강 지역 없음", copy(base, base.fields(), List.of(), base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), base.intro()));
        cases.put("출강 지역 31개", copy(base, base.fields(), many, base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), base.intro()));
        cases.put("협의인데 금액", copy(base, base.fields(), base.regions(), base.baseSido(), "NEGOTIABLE", 1000, base.contactEmail(), base.intro()));
        cases.put("시간당인데 금액 없음", copy(base, base.fields(), base.regions(), base.baseSido(), "HOURLY", null, base.contactEmail(), base.intro()));
        cases.put("음수 금액", copy(base, base.fields(), base.regions(), base.baseSido(), "PER_LECTURE", -1, base.contactEmail(), base.intro()));
        cases.put("모르는 강의료 기준", copy(base, base.fields(), base.regions(), base.baseSido(), "DAILY", 1, base.contactEmail(), base.intro()));
        cases.put("이메일 형식", copy(base, base.fields(), base.regions(), base.baseSido(), base.feeType(), base.feeAmount(), "no-at-sign", base.intro()));
        cases.put("소개 1001자", copy(base, base.fields(), base.regions(), base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), "가".repeat(1001)));
        cases.put("소개 공백", copy(base, base.fields(), base.regions(), base.baseSido(), base.feeType(), base.feeAmount(), base.contactEmail(), "   "));
        cases.forEach((label, bad) -> {
            var e = assertThrows(ResponseStatusException.class, () -> profiles.save(ME, bad), label);
            assertEquals(400, e.getStatusCode().value(), label);
            assertNotNull(e.getReason(), label + " 사유 문구");
        });
        assertEquals(0, count("instructor_profiles", ME));
        assertEquals("USER", role(ME));
    }

    // ---------- 직업·활동, 출강 사례, 세부 분야 (결정 021 G·H) ----------

    static InstructorProfiles.SpecialtyInput sp(String field, String tag) { return new InstructorProfiles.SpecialtyInput(field, tag); }
    static InstructorProfiles.Input speaker(InstructorProfiles.Input i, String job, String history, List<InstructorProfiles.SpecialtyInput> specialties) {
        return new InstructorProfiles.Input(i.intro(), i.fields(), i.mainTopics(), i.careerSummary(), i.baseSido(), i.baseSigungu(), i.regions(),
                i.feeType(), i.feeAmount(), i.contactPhone(), i.contactEmail(), job, history, specialties);
    }
    long countSpecialties(long user) { return count("instructor_specialties", user); }

    @Test void speakerFieldsAreSavedSortedAndPublic() {
        // input() 의 분야는 INDUSTRIAL_SAFETY, LEADERSHIP. 설정 목록 순서는 CATALOG(코드 이름순)를 따른다.
        var saved = profiles.save(ME, speaker(input(), "  기업교육 강사 ", "  IT 기업 리더 온보딩  ",
                List.of(sp("LEADERSHIP", " 피드백 "), sp("INDUSTRIAL_SAFETY", "중대재해"), sp("LEADERSHIP", "팀 리더십"), sp("LEADERSHIP", "피드백"))));
        assertEquals("기업교육 강사", saved.jobTitle(), "앞뒤 공백 제거");
        assertEquals("IT 기업 리더 온보딩", saved.lectureHistory());
        var expected = List.of(new InstructorProfiles.Specialty("INDUSTRIAL_SAFETY", "산업안전", "중대재해"),
                new InstructorProfiles.Specialty("LEADERSHIP", "리더십", "팀 리더십"), new InstructorProfiles.Specialty("LEADERSHIP", "리더십", "피드백"));
        assertEquals(expected, saved.specialties(), "중복 제거, 분야 목록 순서 → 태그 순");
        var view = profiles.publicView(ME).orElseThrow();
        assertEquals("기업교육 강사", view.jobTitle());
        assertEquals("IT 기업 리더 온보딩", view.lectureHistory());
        assertEquals(expected, view.specialties());
        assertFalse(view.toString().contains("teacher@example.test"), "새 칸을 더해도 공개 응답에 연락처 없음(결정 009)");

        // 다시 저장하면 세부 분야는 통째로 바뀌고, 출강 사례를 비우면 null
        var resaved = profiles.save(ME, speaker(input(), "스피치 코치", "   ", List.of(sp("INDUSTRIAL_SAFETY", "안전 문화"))));
        assertEquals(List.of(new InstructorProfiles.Specialty("INDUSTRIAL_SAFETY", "산업안전", "안전 문화")), resaved.specialties());
        assertNull(resaved.lectureHistory());
        assertEquals(1, countSpecialties(ME));
        profiles.save(ME, input());
        assertEquals(List.of(), profiles.own(ME).orElseThrow().specialties(), "세부 분야는 선택");
    }

    @Test void profileSavedBeforeDecision021ReadsAsNull() {
        becomeInstructor(ME);
        jdbc.sql("UPDATE instructor_profiles SET job_title = NULL WHERE user_id = :u").param("u", ME).update();
        var view = profiles.publicView(ME).orElseThrow();
        assertNull(view.jobTitle(), "08 전에 저장된 행은 직업·활동이 비어 있음");
        assertEquals(List.of(), view.specialties());
    }

    @Test void invalidSpeakerFieldsAreRejectedWithoutWriting() {
        becomeInstructor(ME);
        profiles.save(ME, speaker(input(), "기업교육 강사", null, List.of(sp("LEADERSHIP", "피드백"))));
        var nine = new ArrayList<InstructorProfiles.SpecialtyInput>();
        for (int k = 0; k < 9; k++) nine.add(sp("LEADERSHIP", "태그" + k));
        var eight = new ArrayList<>(nine.subList(0, 8));
        eight.add(sp("LEADERSHIP", " 태그0 "));   // 중복은 빼고 센다
        Map<String, InstructorProfiles.Input> cases = new LinkedHashMap<>();
        cases.put("직업·활동 없음", speaker(input(), null, null, List.of()));
        cases.put("직업·활동 공백", speaker(input(), "  ", null, List.of()));
        cases.put("직업·활동 31자", speaker(input(), "가".repeat(31), null, List.of()));
        cases.put("출강 사례 501자", speaker(input(), "강사", "가".repeat(501), List.of()));
        cases.put("세부 분야 21자", speaker(input(), "강사", null, List.of(sp("LEADERSHIP", "가".repeat(21)))));
        cases.put("세부 분야 공백", speaker(input(), "강사", null, List.of(sp("LEADERSHIP", " "))));
        cases.put("고르지 않은 분야의 세부 분야", speaker(input(), "강사", null, List.of(sp("PRIVACY", "개인정보"))));
        cases.put("분야 코드 없음", speaker(input(), "강사", null, List.of(sp(null, "피드백"))));
        cases.put("세부 분야 9개", speaker(input(), "강사", null, nine));
        cases.forEach((label, bad) -> {
            var e = assertThrows(ResponseStatusException.class, () -> profiles.save(ME, bad), label);
            assertEquals(400, e.getStatusCode().value(), label);
            assertNotNull(e.getReason(), label + " 사유 문구");
        });
        var kept = profiles.own(ME).orElseThrow();
        assertEquals("기업교육 강사", kept.jobTitle(), "실패한 저장은 아무것도 바꾸지 않음");
        assertEquals(1, countSpecialties(ME));
        assertEquals(8, profiles.save(ME, speaker(input(), "강사", null, eight)).specialties().size(), "중복을 뺀 8개는 됨");
    }

    @Test void adminCannotBecomeInstructor() {
        assertEquals(403, status(() -> profiles.save(ADMIN, input())));
        assertEquals(0, count("instructor_profiles", ADMIN));
    }

    // ---------- 요일 규칙 (결정 003, 007 D13) ----------

    @Test void scheduleWritesNeedAProfile() {
        assertEquals(409, status(() -> schedules.replaceRules(CLIENT, List.of(rule(1, "09:00", "18:00")))));
        assertEquals(409, status(() -> schedules.addBlock(CLIENT, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(10, 0), null))));
        assertEquals(404, status(() -> schedules.publicCalendar(CLIENT, null, null)));
    }

    @Test void rulesAreMergedAndOverlapsOrBadTimesAreRejected() {
        becomeInstructor(ME);
        var saved = schedules.replaceRules(ME, List.of(rule(3, "10:00", "18:00"), rule(1, "12:00", "15:00"), rule(1, "09:00", "12:00")));
        assertEquals(List.of(new InstructorSchedules.RuleView(1, "09:00", "15:00"), new InstructorSchedules.RuleView(3, "10:00", "18:00")), saved);
        for (var bad : List.of(List.of(rule(1, "09:00", "12:00"), rule(1, "11:59", "13:00")), List.of(rule(1, "18:00", "18:00")),
                List.of(rule(1, "22:00", "02:00")), List.of(rule(1, "09:00", "24:00")), List.of(rule(1, "9:00", "10:00")),
                List.of(rule(8, "09:00", "10:00")), List.of(rule(0, "09:00", "10:00")))) {
            assertEquals(400, status(() -> schedules.replaceRules(ME, bad)), bad.toString());
        }
        assertEquals(saved, schedules.rules(ME), "실패한 변경은 기존 규칙을 건드리지 않음");
        assertEquals(List.of(), schedules.replaceRules(ME, List.of()), "모두 지우기");
    }

    @Test void rulesCannotUncoverAFutureConfirmedLecture() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00")));
        long booked = booking(ME, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        var c = conflict(() -> schedules.replaceRules(ME, List.of(rule(1, "13:00", "18:00"))));
        assertEquals(List.of(new InstructorSchedules.ConflictItem(booked, MON.atTime(10, 0), MON.atTime(12, 0), "확정된 강의가 가능 시간 밖으로 나갑니다")), c.conflicts);
        assertEquals(List.of(new InstructorSchedules.RuleView(1, "09:00", "18:00")), schedules.rules(ME), "409 이면 저장 안 함");
        assertEquals(List.of(new InstructorSchedules.RuleView(1, "10:00", "12:00")),
                schedules.replaceRules(ME, List.of(rule(1, "10:00", "12:00"))), "강의 시간을 정확히 덮는 규칙은 허용(D2)");
        // 지난 강의·취소된 강의는 막지 않는다.
        booking(ME, LocalDate.of(2029, 12, 31).atTime(10, 0), LocalDate.of(2029, 12, 31).atTime(12, 0), "COMPLETED");
        booking(ME, TUE.atTime(10, 0), TUE.atTime(12, 0), "CANCELLED");
        assertEquals(409, status(() -> schedules.replaceRules(ME, List.of())), "앞으로의 확정 강의(월 10~12)는 여전히 지켜짐");
        jdbc.sql("UPDATE bookings SET status='CANCELLED' WHERE id=:id").param("id", booked).update();
        assertEquals(List.of(), schedules.replaceRules(ME, List.of()));
    }

    // ---------- 외부 일정 (결정 003·004·007) ----------

    @Test void blockOverConfirmedLectureIs409ButTouchingIsAllowed() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00")));
        long booked = booking(ME, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        var c = conflict(() -> schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(11, 0), MON.atTime(13, 0), "치과")));
        assertEquals(booked, ((InstructorSchedules.ConflictItem) c.conflicts.getFirst()).bookingId());
        assertEquals(0, count("schedule_blocks", ME));
        var touching = schedules.addBlock(ME, new InstructorSchedules.BlockInput("EXTERNAL_LECTURE", MON.atTime(12, 0), MON.atTime(13, 0), "다른 기관"));
        assertEquals("EXTERNAL_LECTURE", touching.kind());
        assertEquals(1, count("schedule_blocks", ME), "맞닿음·이동 여유 구간만 겹치는 것은 강사 판단(4단계 해석)");
        booking(ME, TUE.atTime(10, 0), TUE.atTime(12, 0), "CANCELLED");
        assertEquals(200, status(() -> schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", TUE.atTime(10, 0), TUE.atTime(12, 0), null))),
                "취소된 강의는 막지 않음");
    }

    @Test void blockInputIsValidated() {
        becomeInstructor(ME);
        var past = new InstructorSchedules.BlockInput("PERSONAL", TODAY.minusDays(1).atTime(9, 0), TODAY.minusDays(1).atTime(10, 0), null);
        var reversed = new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(11, 0), MON.atTime(10, 0), null);
        var kind = new InstructorSchedules.BlockInput("HOLIDAY", MON.atTime(9, 0), MON.atTime(10, 0), null);
        var memo = new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(10, 0), "메".repeat(201));
        for (var bad : List.of(past, reversed, kind, memo)) assertEquals(400, status(() -> schedules.addBlock(ME, bad)), bad.toString());
        assertEquals(0, count("schedule_blocks", ME));
    }

    @Test void onlyTheOwnerCanDeleteABlock() {
        becomeInstructor(ME); becomeInstructor(OTHER);
        long id = schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(10, 0), null)).id();
        assertEquals(404, status(() -> schedules.deleteBlock(OTHER, id)));
        assertEquals(1, count("schedule_blocks", ME));
        schedules.deleteBlock(ME, id);
        assertEquals(0, count("schedule_blocks", ME));
        assertEquals(404, status(() -> schedules.deleteBlock(ME, id)));
    }

    // ---------- 달력 (요구서 5-3, 7장 "캘린더가 실제 일정과 일치") ----------

    @Test void publicCalendarShowsOnlyBookableTimes() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00"), rule(2, "09:00", "18:00")));
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(13, 0), MON.atTime(14, 0), "사적인 메모"));
        booking(ME, TUE.atTime(10, 0), TUE.atTime(12, 0), "CONFIRMED");
        var calendar = schedules.publicCalendar(ME, null, null);
        assertEquals(TODAY.plusDays(3), calendar.firstBookableDate());
        assertEquals(TODAY.plusDays(89), calendar.lastVisibleDate());
        assertEquals(90, calendar.days().size(), "오늘부터 90일");
        var byDate = new HashMap<LocalDate, InstructorSchedules.PublicDay>();
        calendar.days().forEach(d -> byDate.put(d.date(), d));
        assertFalse(byDate.get(TODAY).available(), "오늘(화)은 사전 일수 전");
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "13:00"), new InstructorSchedules.Window("14:00", "18:00")), byDate.get(MON).windows());
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "09:30"), new InstructorSchedules.Window("12:30", "18:00")), byDate.get(TUE).windows());
        assertFalse(byDate.get(MON.plusDays(2)).available(), "수요일 규칙 없음");
        assertFalse(calendar.toString().contains("사적인 메모"), "공개 달력에는 일정 내용이 없음(결정 009)");
        assertEquals(List.of(MON, TUE), List.of(schedules.publicCalendar(ME, MON, TUE).days().get(0).date(),
                schedules.publicCalendar(ME, MON, TUE).days().get(1).date()), "기간 지정");
        assertEquals(0, schedules.publicCalendar(ME, TODAY.plusDays(200), null).days().size(), "공개 기간 밖");
    }

    /** 달력에 보이는 칸과 요청 검사(check)가 90일 전체 30분 단위에서 같은 답을 내는지. */
    @Test void publicCalendarAgreesWithRequestCheckEverywhere() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "12:00"), rule(1, "13:00", "18:00"), rule(3, "10:00", "20:00"), rule(6, "08:00", "12:00")));
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("EXTERNAL_LECTURE", MON.atTime(15, 0), MON.atTime(16, 0), null));
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.plusDays(2).atStartOfDay(), MON.plusDays(4).atTime(10, 0), null));
        booking(ME, MON.plusDays(7).atTime(10, 0), MON.plusDays(7).atTime(11, 0), "CONFIRMED");
        booking(ME, MON.plusDays(9).atTime(17, 0), MON.plusDays(9).atTime(19, 0), "CONFIRMED");
        var calendar = schedules.publicCalendar(ME, null, null);
        var schedule = schedules.load(ME, TODAY, TODAY.plusDays(89));
        int compared = 0, available = 0;
        for (var day : calendar.days()) for (int a = 0; a < 48; a++) for (int len = 1; len <= 8 && a + len <= 48; len++) {
            var wanted = new TimeRange(day.date().atStartOfDay().plusMinutes(30L * a), day.date().atStartOfDay().plusMinutes(30L * (a + len)));
            boolean shown = day.windows().stream().anyMatch(w -> !wanted.start().toLocalTime().isBefore(LocalTime.parse(w.start()))
                    && !wanted.end().toLocalTime().isAfter(LocalTime.parse(w.end())) && wanted.end().toLocalDate().equals(day.date()));
            boolean ok = schedule.check(wanted).isEmpty();
            assertEquals(shown, ok, () -> day.date() + " " + wanted);
            compared++; if (ok) available++;
        }
        assertTrue(compared > 30_000 && available > 1_000, "비교 " + compared + ", 가능 " + available);
    }

    @Test void ownCalendarShowsEverythingToTheInstructor() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00")));
        var block = schedules.addBlock(ME, new InstructorSchedules.BlockInput("EXTERNAL_LECTURE", MON.atTime(14, 0), MON.atTime(15, 0), "OO공사 강의"));
        long booked = booking(ME, MON.atTime(10, 0), MON.atTime(11, 0), "CONFIRMED");
        var own = schedules.ownCalendar(ME, MON, MON);
        assertEquals(List.of(block), own.blocks());
        assertEquals(List.of(new InstructorSchedules.BookingView(booked, MON.atTime(10, 0), MON.atTime(11, 0), "CONFIRMED")), own.bookings());
        var day = own.days().getFirst();
        assertTrue(day.bookable());
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "18:00")), day.rules());
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "09:30"), new InstructorSchedules.Window("11:30", "13:30"),
                new InstructorSchedules.Window("15:30", "18:00")), day.open());
        assertEquals(400, status(() -> schedules.ownCalendar(ME, MON, MON.plusDays(90))), "한 번에 90일까지");
        assertEquals(90, schedules.ownCalendar(ME, MON, MON.plusDays(89)).days().size());
    }

    // ---------- 잠금 (결정 006) ----------

    /** 외부 일정 등록은 강사 행 잠금을 기다린다. 6b 의 동시성 테스트가 기대는 전제를 미리 확인한다. */
    @Test void blockWriteWaitsForTheInstructorLock() throws Exception {
        becomeInstructor(ME);
        var tx = InstructorLock.readCommitted(transactions);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> tx.executeWithoutResult(s -> {
                InstructorLock.lock(jdbc, ME);
                locked.countDown();
                await(release);
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            Future<InstructorSchedules.BlockView> writer = pool.submit(() ->
                    schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(10, 0), null)));
            assertThrows(TimeoutException.class, () -> writer.get(500, TimeUnit.MILLISECONDS), "잠금을 쥔 동안에는 끝나지 않아야 함");
            assertEquals(0, count("schedule_blocks", ME));
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            assertNotNull(writer.get(5, TimeUnit.SECONDS));
            assertEquals(1, count("schedule_blocks", ME));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }

}
