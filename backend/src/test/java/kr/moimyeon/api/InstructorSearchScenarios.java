package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 4b 강사 찾기 시나리오 (요구서 5-2, 7장 "분야·지역·날짜 가능 여부 필터 결과 정확성").
 * InstructorServiceScenarios 를 이어받아 H2(InstructorServiceH2Test)와 MySQL(MySqlBookingInstructorIT)에서 같이 돈다.
 */
abstract class InstructorSearchScenarios extends InstructorServiceScenarios {
    static final BookingPolicy THREE_PER_PAGE = new BookingPolicy(Duration.ofHours(48), 3, Duration.ofMinutes(30), 3, 90, Duration.ofHours(1), 3);
    InstructorSearch search;
    InstructorSearch paged;
    long nextUser = 100;

    @BeforeEach void setUpSearch() {
        search = new InstructorSearch(jdbc, POLICY, clock, CATALOG, schedules);
        paged = new InstructorSearch(jdbc, THREE_PER_PAGE, clock, CATALOG, schedules);
    }

    long instructor(List<String> fields, List<InstructorProfiles.Region> regions, List<InstructorSchedules.RuleInput> rules) {
        long id = nextUser++;
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "s" + id + "@example.test").param("n", "강사" + id).update();
        var base = input();
        profiles.save(id, new InstructorProfiles.Input(base.intro(), fields, base.mainTopics(), base.careerSummary(), "SEOUL", null,
                regions, base.feeType(), base.feeAmount(), base.contactPhone(), base.contactEmail(), base.jobTitle(), null, List.of()));
        schedules.replaceRules(id, rules);
        return id;
    }
    long instructor(List<InstructorSchedules.RuleInput> rules) {
        return instructor(List.of("LEADERSHIP"), List.of(new InstructorProfiles.Region("SEOUL", null)), rules);
    }
    static InstructorProfiles.Region region(String sido, String sigungu) { return new InstructorProfiles.Region(sido, sigungu); }
    static InstructorSearch.Query query(String field, String sido, String sigungu) { return new InstructorSearch.Query(field, sido, sigungu, null, null, null, null); }
    static InstructorSearch.Query at(LocalDate date, String start, String end) { return new InstructorSearch.Query(null, null, null, date, start, end, null); }
    static List<Long> ids(InstructorSearch.Page page) { return page.items().stream().map(InstructorSearch.Card::userId).toList(); }

    /** 다음 페이지가 없을 때까지 넘기며 모은다. 페이지 크기·중복·순서를 같이 확인한다. */
    static List<Long> allPages(InstructorSearch s, InstructorSearch.Query q, int pageSize) {
        var out = new ArrayList<Long>();
        Long after = null;
        for (int guard = 0; guard < 1000; guard++) {
            var page = s.search(new InstructorSearch.Query(q.field(), q.sido(), q.sigungu(), q.date(), q.start(), q.end(), after));
            assertTrue(page.items().size() <= pageSize);
            if (page.nextCursor() != null) {
                assertEquals(pageSize, page.items().size(), "다음 페이지가 있으면 이번 페이지는 꽉 차 있어야 함");
                assertEquals(page.items().getLast().userId(), page.nextCursor());
            }
            out.addAll(ids(page));
            if (page.nextCursor() == null) {
                assertEquals(new ArrayList<>(new TreeSet<>(out)), out, "id 오름차순, 중복 없음");
                return out;
            }
            after = page.nextCursor();
        }
        throw new AssertionError("pages did not end");
    }

    static final List<InstructorSchedules.RuleInput> MON_9_18 = List.of(rule(1, "09:00", "18:00"));

    // ---------- 분야·지역 ----------

    @Test void filtersByFieldAndRegion() {
        long seoul = instructor(List.of("PRIVACY"), List.of(region("SEOUL", null)), MON_9_18);
        long seongnam = instructor(List.of("LEADERSHIP", "PRIVACY"), List.of(region("GYEONGGI", "성남시")), MON_9_18);
        long busan = instructor(List.of("DIGITAL_IT"), List.of(region("BUSAN", "해운대구"), region("SEOUL", "강남구")), List.of());
        assertEquals(List.of(seoul, seongnam, busan), ids(search.search(query(null, null, null))));
        assertEquals(List.of(seoul, seongnam), ids(search.search(query("PRIVACY", null, null))));
        assertEquals(List.of(seongnam), ids(search.search(query(null, "GYEONGGI", null))), "시/도만: 그 시/도 어디든");
        assertEquals(List.of(seongnam), ids(search.search(query(null, "GYEONGGI", "성남시"))));
        assertEquals(List.of(), ids(search.search(query(null, "GYEONGGI", "수원시"))));
        assertEquals(List.of(seoul), ids(search.search(query(null, "SEOUL", "중구"))), "시/도 전체(*) 강사는 모든 시/군/구에 나옴");
        assertEquals(List.of(seoul, busan), ids(search.search(query(null, "SEOUL", "강남구"))));
        assertEquals(List.of(busan), ids(search.search(query("DIGITAL_IT", "SEOUL", null))));
        var card = search.search(query("PRIVACY", "GYEONGGI", null)).items().getFirst();
        assertEquals(CATALOG.fields().stream().filter(Set.of("PRIVACY", "LEADERSHIP")::contains).toList(),
                card.fields().stream().map(InstructorProfiles.Field::code).toList(), "분야는 목록 순서");
        assertEquals("경기도", card.regions().getFirst().sidoName());
        assertNull(card.windows(), "날짜를 안 넣으면 가능 시간 없음");
    }

    @Test void searchCardsCarryNoContact() {
        instructor(MON_9_18);
        assertTrue(Arrays.stream(InstructorSearch.Card.class.getRecordComponents())
                .noneMatch(c -> c.getName().toLowerCase(Locale.ROOT).matches(".*(contact|phone|email).*")));
        assertFalse(search.search(query(null, null, null)).toString().contains("teacher@example.test"));
    }

    @Test void invalidSearchInputIs400() {
        var cases = List.of(query("COOKING", null, null), query(null, "서울", null), query(null, null, "중구"),
                new InstructorSearch.Query(null, null, null, null, "10:00", "12:00", null),
                new InstructorSearch.Query(null, null, null, MON, "10:00", null, null),
                new InstructorSearch.Query(null, null, null, MON, "12:00", "12:00", null),
                new InstructorSearch.Query(null, null, null, MON, "10:00", "24:00", null),
                new InstructorSearch.Query(null, null, null, null, null, null, -1L));
        for (var q : cases) {
            var e = assertThrows(ResponseStatusException.class, () -> search.search(q), q.toString());
            assertEquals(400, e.getStatusCode().value(), q.toString());
        }
    }

    // ---------- 키워드·직업·활동·세부 분야 (결정 021 L·M) ----------

    /** 이름·대표 강의·소개·경력·직업·세부 분야를 직접 정한 강사. 출강 지역은 서울 전체. */
    long speaker(String name, String job, String topics, String intro, String career, List<String> fields,
                 List<InstructorProfiles.SpecialtyInput> specialties, List<InstructorSchedules.RuleInput> rules) {
        long id = nextUser++;
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "k" + id + "@example.test").param("n", name).update();
        var b = input();
        profiles.save(id, new InstructorProfiles.Input(intro, fields, topics, career, "SEOUL", null, List.of(region("SEOUL", null)),
                b.feeType(), b.feeAmount(), b.contactPhone(), b.contactEmail(), job, null, specialties));
        schedules.replaceRules(id, rules);
        return id;
    }
    static InstructorSearch.Query find(String q, List<String> jobs, List<String> tags) {
        return new InstructorSearch.Query(null, null, null, null, null, null, null, q, jobs, tags);
    }
    static InstructorSearch.Query find(String q, List<String> jobs, List<String> tags, LocalDate date, String start, String end) {
        return new InstructorSearch.Query(null, null, null, date, start, end, null, q, jobs, tags);
    }

    @Test void keywordJobAndTagFiltersCombineWithOtherConditions() {
        long seo = speaker("서지안", "기업교육 강사", "신임 팀장 피드백 실습", "팀장이 바로 쓰는 피드백", "조직개발 9년",
                List.of("LEADERSHIP"), List.of(sp("LEADERSHIP", "팀 리더십"), sp("LEADERSHIP", "피드백")), MON_9_18);
        long kim = speaker("김도현", "IT 실무 전문가", "생성형 AI로 문서 업무 줄이기", "직무별 사례로 익힘", "업무 자동화 7년",
                List.of("DIGITAL_IT"), List.of(sp("DIGITAL_IT", "생성형 AI")), List.of(rule(2, "09:00", "18:00")));
        long lee = speaker("이민재", "스피치 코치", "설득력 있는 3분 발표", "발표 구조 설계", "기업 리더 코칭 10년",
                List.of("COMMUNICATION_CS", "LEADERSHIP"), List.of(sp("COMMUNICATION_CS", "프레젠테이션"), sp("LEADERSHIP", "피드백")), MON_9_18);
        long none = speaker("박은서", "진로교육 강사", "나의 강점을 직업으로", "학생 진로 계획", "진로 프로그램 8년",
                List.of("HUMANITIES"), List.of(), MON_9_18);

        assertEquals(List.of(kim), ids(search.search(find("김도현", null, null))), "이름");
        assertEquals(List.of(seo, lee), ids(search.search(find("피드백", null, null))), "대표 강의·소개·세부 분야 어디든");
        assertEquals(List.of(kim), ids(search.search(find("ai", null, null))), "대소문자 구분 없음");
        assertEquals(List.of(seo, lee), ids(search.search(find("리더", null, null))), "경력(기업 리더)·세부 분야(팀 리더십)");
        assertEquals(List.of(lee), ids(search.search(find("스피치", null, null))), "직업·활동");
        assertEquals(List.of(none), ids(search.search(find("  진로 프로그램 ", null, null))), "앞뒤 공백은 지움");
        assertEquals(List.of(seo, kim, lee, none), ids(search.search(find("  ", null, null))), "빈 검색어는 조건 없음");

        assertEquals(List.of(seo, lee), ids(search.search(find(null, List.of("스피치 코치", "기업교육 강사"), null))), "직업은 하나라도 맞으면");
        assertEquals(List.of(kim, lee), ids(search.search(find(null, null, List.of("생성형 AI", "프레젠테이션")))), "세부 분야도 하나라도 맞으면");
        assertEquals(List.of(seo, lee), ids(search.search(find(null, null, List.of("피드백")))), "같은 태그는 분야가 달라도 찾음");
        assertEquals(List.of(), ids(search.search(find(null, null, List.of("피드")))), "세부 분야 필터는 부분 일치가 아님");

        assertEquals(List.of(lee), ids(search.search(find("피드백", List.of("스피치 코치"), List.of("피드백")))), "키워드·직업·세부 분야는 AND");
        var fieldAndKeyword = new InstructorSearch.Query("COMMUNICATION_CS", "SEOUL", null, null, null, null, null, "피드백", List.of(), List.of());
        assertEquals(List.of(lee), ids(search.search(fieldAndKeyword)), "기존 분야·지역 조건과 AND");
        assertEquals(List.of(seo, lee), ids(search.search(find("피드백", null, null, MON, "10:00", "12:00"))), "날짜+시간과 AND");
        booking(seo, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        assertEquals(List.of(lee), ids(search.search(find("피드백", null, null, MON, "10:00", "12:00"))), "확정 강의와 겹치는 강사는 빠짐");
        assertEquals(List.of(seo, lee), ids(search.search(find("피드백", null, null, MON, null, null))), "날짜만: 그 날 다른 시간이 남아 있으면 나옴");
        assertEquals(List.of(kim), ids(search.search(find("AI", List.of("IT 실무 전문가"), null, TUE, null, null))));
        assertEquals(List.of(), ids(search.search(find("AI", null, null, MON, null, null))), "김도현은 월요일 규칙이 없음");

        var card = search.search(find("이민재", null, null)).items().getFirst();
        assertEquals("스피치 코치", card.jobTitle());
        assertEquals(List.of("프레젠테이션", "피드백"), card.specialties(), "분야 목록 순서(COMMUNICATION_CS → LEADERSHIP) → 태그 순");
        assertEquals(List.of(), search.search(find("박은서", null, null)).items().getFirst().specialties());
    }

    @Test void keywordTreatsLikeWildcardsAsPlainText() {
        long percent = speaker("강사갑", "강사", "출석률 100% 달성 비법", "소개", "경력", List.of("LEADERSHIP"), List.of(), MON_9_18);
        long underscore = speaker("강사을", "강사", "snake_case 이름 짓기", "소개", "경력", List.of("LEADERSHIP"), List.of(), MON_9_18);
        long bang = speaker("강사병", "강사", "느낌표! 쓰기", "소개", "경력", List.of("LEADERSHIP"), List.of(), MON_9_18);
        speaker("강사정", "강사", "평범한 강의", "소개", "경력", List.of("LEADERSHIP"), List.of(), MON_9_18);
        assertEquals(List.of(percent), ids(search.search(find("%", null, null))), "%는 아무 글자가 아니라 % 자체");
        assertEquals(List.of(percent), ids(search.search(find("100%", null, null))));
        assertEquals(List.of(underscore), ids(search.search(find("_", null, null))), "_ 는 한 글자 아무거나가 아니라 _ 자체");
        assertEquals(List.of(bang), ids(search.search(find("!", null, null))), "이스케이프 문자 자체도 찾음");
        assertEquals(List.of(), ids(search.search(find("평범_", null, null))));
    }

    @Test void keywordSearchPagesWithoutGaps() {
        var matched = new ArrayList<Long>();
        for (int i = 0; i < 8; i++) {
            long id = speaker("강사" + i, i % 2 == 0 ? "기업교육 강사" : "스피치 코치", i % 2 == 0 ? "리더십 기초" : "발표", "소개", "경력",
                    List.of("LEADERSHIP"), List.of(), MON_9_18);
            if (i % 2 == 0) matched.add(id);
        }
        var q = find("리더십", null, null);
        var out = new ArrayList<Long>();
        Long after = null;
        do {
            var page = paged.search(q.withAfter(after));
            out.addAll(ids(page));
            after = page.nextCursor();
        } while (after != null);
        assertEquals(matched, out);
        assertEquals(4, out.size(), "페이지 크기 3을 넘어 두 페이지");
    }

    @Test void invalidKeywordJobOrTagInputIs400() {
        var manyJobs = new ArrayList<String>();
        for (int k = 0; k < 11; k++) manyJobs.add("직업" + k);
        var manyTags = new ArrayList<String>();
        for (int k = 0; k < 21; k++) manyTags.add("태그" + k);
        var cases = List.of(find("가".repeat(51), null, null), find(null, manyJobs, null), find(null, List.of("가".repeat(31)), null),
                find(null, null, manyTags), find(null, null, List.of("가".repeat(21))));
        for (var q : cases) {
            var e = assertThrows(ResponseStatusException.class, () -> search.search(q), q.toString());
            assertEquals(400, e.getStatusCode().value(), q.toString());
        }
        assertDoesNotThrow(() -> search.search(find("가".repeat(50), manyJobs.subList(0, 10), manyTags.subList(0, 20))));
        assertDoesNotThrow(() -> search.search(find(null, List.of("", " ", "직업0", "직업0"), null)), "빈 값·중복은 빼고 센다");
    }

    @Test void facetsCountInstructorsPerJobAndTagInCatalogOrder() {
        speaker("가", "기업교육 강사", "주제", "소개", "경력", List.of("LEADERSHIP", "COMMUNICATION_CS"),
                List.of(sp("LEADERSHIP", "피드백"), sp("LEADERSHIP", "코칭"), sp("COMMUNICATION_CS", "피드백")), MON_9_18);
        speaker("나", "기업교육 강사", "주제", "소개", "경력", List.of("LEADERSHIP"), List.of(sp("LEADERSHIP", "피드백")), MON_9_18);
        speaker("다", "스피치 코치", "주제", "소개", "경력", List.of("COMMUNICATION_CS"), List.of(sp("COMMUNICATION_CS", "발표")), MON_9_18);
        long old = speaker("라", "IT 실무 전문가", "주제", "소개", "경력", List.of("DIGITAL_IT"), List.of(), MON_9_18);
        jdbc.sql("UPDATE instructor_profiles SET job_title = NULL WHERE user_id = :u").param("u", old).update();   // 08 전 행

        var f = search.facets();
        assertEquals(List.of(new InstructorSearch.JobCount("기업교육 강사", 2), new InstructorSearch.JobCount("스피치 코치", 1)), f.jobs(),
                "강사 수 많은 순 → 이름 순, 비어 있는 직업은 빠짐");
        assertEquals(List.of("COMMUNICATION_CS", "LEADERSHIP"), f.fields().stream().map(InstructorSearch.FieldTags::code).toList(),
                "세부 분야가 있는 분야만, 분야 목록 순서");
        assertEquals("리더십", f.fields().get(1).label());
        assertEquals(List.of(new InstructorSearch.TagCount("발표", 1), new InstructorSearch.TagCount("피드백", 1)), f.fields().get(0).tags());
        assertEquals(List.of(new InstructorSearch.TagCount("피드백", 2), new InstructorSearch.TagCount("코칭", 1)), f.fields().get(1).tags());
    }

    @Test void facetsKeepOnlyTheTopEntries() {
        for (int i = 0; i < 17; i++) {
            var tags = new ArrayList<InstructorProfiles.SpecialtyInput>();
            // 태그A 17명, B 16, C 15, D 14, E 13, F 12, G 11, Z 12, Y 2 → 9종 중 위 8개만 (강사당 8개 이하)
            for (int t = 0; t <= Math.min(i, 6); t++) tags.add(sp("LEADERSHIP", "태그" + (char) ('A' + t)));
            if (i >= 5) tags.add(sp("LEADERSHIP", "태그Z"));
            if (i < 2) tags.add(sp("LEADERSHIP", "태그Y"));
            speaker("강사" + i, "직업" + (char) ('A' + i), "주제", "소개", "경력", List.of("LEADERSHIP"), tags, MON_9_18);
        }
        speaker("한 명 더", "직업B", "주제", "소개", "경력", List.of("LEADERSHIP"), List.of(), MON_9_18);
        var f = search.facets();
        assertEquals(InstructorSearch.FACET_JOBS, f.jobs().size());
        assertEquals(new InstructorSearch.JobCount("직업B", 2), f.jobs().getFirst());
        assertEquals("직업A", f.jobs().get(1).name());
        var tags = f.fields().getFirst().tags();
        assertEquals(InstructorSearch.FACET_TAGS, tags.size());
        assertEquals(new InstructorSearch.TagCount("태그A", 17), tags.getFirst());
        assertTrue(tags.stream().anyMatch(t -> t.tag().equals("태그Z")), "12명이 쓴 태그Z 도 들어감");
        assertTrue(tags.stream().noneMatch(t -> t.tag().equals("태그Y")), "가장 적은 태그는 잘림");
        assertEquals(List.of("태그A", "태그B", "태그C", "태그D", "태그E", "태그F", "태그Z", "태그G"), tags.stream().map(InstructorSearch.TagCount::tag).toList(),
                "같은 수(F·Z 12명)는 태그 순");
    }

    // ---------- 날짜·시간 (결정 003·004·012) ----------

    @Test void exactTimeFilterFollowsBufferAndBoundaryRules() {
        long booked = instructor(MON_9_18);
        long personal = instructor(MON_9_18);
        long noMonday = instructor(List.of(rule(2, "09:00", "18:00")));
        long split = instructor(List.of(rule(1, "09:00", "12:00"), rule(1, "13:00", "18:00")));
        booking(booked, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        schedules.addBlock(personal, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(10, 0), MON.atTime(12, 0), null));
        assertEquals(List.of(personal), ids(search.search(at(MON, "12:00", "13:00"))), "확정 강의 뒤 30분은 이동 여유, 개인 일정은 여유 없음");
        assertEquals(List.of(booked, personal), ids(search.search(at(MON, "12:30", "13:00"))));
        assertEquals(List.of(booked, personal, split), ids(search.search(at(MON, "09:00", "09:30"))), "여유 시작 시각에 끝나는 시간대");
        assertEquals(List.of(personal, split), ids(search.search(at(MON, "09:00", "09:31"))));
        assertEquals(List.of(booked, personal, split), ids(search.search(at(MON, "13:00", "18:00"))));
        assertEquals(List.of(booked, personal), ids(search.search(at(MON, "12:30", "14:00"))), "규칙 두 개 사이 빈 시간에 걸치면 split 은 불가");
        assertEquals(List.of(noMonday), ids(search.search(at(TUE, "09:00", "18:00"))));
        for (long id : List.of(booked, personal, noMonday, split)) {
            var schedule = schedules.load(id, MON, MON);
            for (String[] w : new String[][] {{"12:00", "13:00"}, {"12:30", "13:00"}, {"09:00", "09:30"}, {"09:00", "09:31"}, {"12:30", "14:00"}}) {
                boolean found = ids(search.search(at(MON, w[0], w[1]))).contains(id);
                assertEquals(schedule.check(new TimeRange(MON.atTime(LocalTime.parse(w[0])), MON.atTime(LocalTime.parse(w[1])))).isEmpty(), found, id + " " + w[0]);
            }
        }
    }

    @Test void dateOnlyFilterNeedsAnyBookableTime() {
        long fullyBlocked = instructor(List.of(rule(1, "09:00", "10:00")));
        long open = instructor(MON_9_18);
        instructor(List.of(rule(2, "09:00", "18:00")));
        schedules.addBlock(fullyBlocked, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(10, 0), null));
        schedules.addBlock(open, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(12, 0), MON.atTime(13, 0), null));
        var page = search.search(at(MON, null, null));
        assertEquals(List.of(open), ids(page));
        assertEquals(Boolean.TRUE, page.dateBookable());
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "12:00"), new InstructorSchedules.Window("13:00", "18:00")),
                page.items().getFirst().windows(), "카드에 그 날 고를 수 있는 시간");
        assertEquals(schedules.publicCalendar(open, MON, MON).days().getFirst().windows(), page.items().getFirst().windows(), "강사 상세 달력과 같은 값");
    }

    @Test void datesOutsideLeadOrVisiblePeriodReturnNothing() {
        var everyDay = new ArrayList<InstructorSchedules.RuleInput>();
        for (int w = 1; w <= 7; w++) everyDay.add(rule(w, "09:00", "18:00"));
        long id = instructor(everyDay);
        for (LocalDate d : List.of(TODAY, TODAY.plusDays(2), TODAY.plusDays(90))) {
            var page = search.search(at(d, "10:00", "11:00"));
            assertEquals(List.of(), page.items(), d.toString());
            assertEquals(Boolean.FALSE, page.dateBookable());
            assertEquals(List.of(), search.search(at(d, null, null)).items());
        }
        assertEquals(List.of(id), ids(search.search(at(TODAY.plusDays(3), "10:00", "11:00"))));
        assertEquals(List.of(id), ids(search.search(at(TODAY.plusDays(89), null, null))));
    }

    // ---------- 페이지 ----------

    @Test void pagesWalkAllMatchesWithoutGapsOrDuplicates() {
        var all = new ArrayList<Long>();
        var open = new ArrayList<Long>();
        for (int i = 0; i < 8; i++) {
            long id = instructor(MON_9_18);
            all.add(id);
            if (i % 2 == 0) schedules.addBlock(id, new InstructorSchedules.BlockInput("PERSONAL", MON.atStartOfDay(), MON.plusDays(1).atStartOfDay(), null));
            else open.add(id);
        }
        assertEquals(all, allPages(paged, query(null, null, null), 3));
        assertEquals(open, allPages(paged, at(MON, null, null), 3), "날짜만: 묶음 사이에 걸러져도 빠짐 없이");
        assertEquals(open, allPages(paged, at(MON, "10:00", "11:00"), 3));
        // 꼭 한 페이지만큼 맞으면 다음 페이지 없음
        schedules.addBlock(open.getLast(), new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(9, 0), MON.atTime(18, 0), null));
        var page = paged.search(at(MON, null, null));
        assertEquals(open.subList(0, 3), ids(page));
        assertNull(page.nextCursor());
    }

    /** 무작위 일정 강사 25명 × 7일 × 시간대 여러 개: 검색 결과 = 강사마다 check()로 계산한 집합. */
    @Test void searchAgreesWithScheduleCheckOnRandomData() {
        var random = new Random(4_2030);
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 25; i++) {
            var rules = new ArrayList<InstructorSchedules.RuleInput>();
            for (int w = 1; w <= 7; w++) {
                if (random.nextInt(3) == 0) continue;
                int a = 6 + random.nextInt(6), b = a + 1 + random.nextInt(5);
                rules.add(rule(w, String.format("%02d:00", a), String.format("%02d:%02d", b, random.nextBoolean() ? 0 : 30)));
                if (random.nextBoolean() && b + 1 < 22) rules.add(rule(w, String.format("%02d:00", b + 1), String.format("%02d:00", Math.min(23, b + 2 + random.nextInt(4)))));
            }
            long id = instructor(rules);
            ids.add(id);
            for (int k = 0; k < random.nextInt(4); k++) {
                LocalDateTime s = MON.plusDays(random.nextInt(7)).atTime(6 + random.nextInt(14), random.nextBoolean() ? 0 : 30);
                schedules.addBlock(id, new InstructorSchedules.BlockInput(random.nextBoolean() ? "PERSONAL" : "EXTERNAL_LECTURE", s,
                        s.plusMinutes(30L * (1 + random.nextInt(6))), null));
            }
            for (int k = 0; k < random.nextInt(3); k++) {
                LocalDateTime s = MON.plusDays(random.nextInt(7)).atTime(6 + random.nextInt(14), random.nextBoolean() ? 0 : 30);
                try { booking(id, s, s.plusMinutes(30L * (1 + random.nextInt(6))), "CONFIRMED"); } catch (DuplicateKeyException sameStart) { /* 같은 시작 시각은 DB 가 막음 */ }
            }
        }
        var loaded = schedules.loadMany(ids, MON, MON.plusDays(6));
        int queries = 0, hits = 0;
        for (int d = 0; d < 7; d++) {
            LocalDate date = MON.plusDays(d);
            for (long id : ids) assertEquals(schedules.load(id, date, date).bookableWindows(date), loaded.get(id).bookableWindows(date), "loadMany = load");
            var expectedDay = ids.stream().filter(id -> !loaded.get(id).bookableWindows(date).isEmpty()).toList();
            assertEquals(expectedDay, allPages(paged, at(date, null, null), 3), date + " 날짜만");
            for (int k = 0; k < 12; k++) {
                int a = 12 + random.nextInt(24), len = 1 + random.nextInt(8);
                var range = new TimeRange(date.atStartOfDay().plusMinutes(30L * a), date.atStartOfDay().plusMinutes(30L * (a + len)));
                String s = range.start().toLocalTime().toString(), e = range.end().toLocalTime().toString();
                var expected = ids.stream().filter(id -> loaded.get(id).check(range).isEmpty()).toList();
                assertEquals(expected, allPages(paged, at(date, s, e), 3), date + " " + s + "~" + e);
                queries++; hits += expected.size();
            }
        }
        assertTrue(queries == 84 && hits > 20, "시간대 질의 " + queries + "개, 맞는 강사 합계 " + hits);
    }
}
