package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 5단계 섭외 요청 시나리오 (요구서 6-2, 6-4 섭외자 취소, 7장 "일정과 요청 생성", 결정 005·009·010·014).
 * H2(InstructorServiceH2Test)와 MySQL(MySqlBookingInstructorIT)에서 같이 돈다. 동시 요청은 MySqlBookingRequestConcurrencyIT.
 */
abstract class BookingRequestScenarios extends InstructorSearchScenarios {
    BookingRequests requests;

    @BeforeEach void setUpRequests() {
        requests = new BookingRequests(jdbc, POLICY, clock, CATALOG, profiles, schedules, transactions);
    }

    /** 요청 시나리오의 출발점: ME 가 월·화 09~18시 강사. 4a·4b 시나리오의 출발 상태는 건드리지 않도록 각 테스트에서 부른다. */
    void meTeachesMondayAndTuesday() {
        becomeInstructor(ME);
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00"), rule(2, "09:00", "18:00")));
    }

    static BookingRequests.SlotInput slot(LocalDate d, String s, String e) {
        return new BookingRequests.SlotInput(d.atTime(LocalTime.parse(s)), d.atTime(LocalTime.parse(e)));
    }
    static BookingRequests.Input req(long instructor, BookingRequests.SlotInput... slots) {
        return new BookingRequests.Input(instructor, "모이면시청", "김담당", "010-2222-3333", "직장 내 괴롭힘 예방", "오전 선호", "전 직원",
                40, "SEOUL", "중구", "시청로 1", 500000, List.of(slots));
    }
    long countRequests() { return jdbc.sql("SELECT COUNT(*) FROM booking_requests").query(Long.class).single(); }
    long countSlots() { return jdbc.sql("SELECT COUNT(*) FROM booking_request_slots").query(Long.class).single(); }
    long countHistory() { return jdbc.sql("SELECT COUNT(*) FROM booking_status_history").query(Long.class).single(); }
    String requestStatus(long id) { return jdbc.sql("SELECT status FROM booking_requests WHERE id = :id").param("id", id).query(String.class).single(); }
    List<String> slotStatuses(long request) {
        return jdbc.sql("SELECT status FROM booking_request_slots WHERE request_id = :r ORDER BY preference_rank").param("r", request).query(String.class).list();
    }
    /** "엔티티:이전→다음:사유:처리자" 목록, 쓴 순서대로 */
    List<String> history() {
        return jdbc.sql("SELECT entity_type, from_status, to_status, reason, actor_type, actor_id FROM booking_status_history ORDER BY id")
                .query((rs, n) -> rs.getString(1) + ":" + rs.getString(2) + "→" + rs.getString(3) + ":" + rs.getString(4) + ":"
                        + rs.getString(5) + (rs.getObject(6) == null ? "" : "#" + rs.getLong(6))).list();
    }
    void advance(Duration d) { clock.instant = clock.instant.plus(d); }

    // ---------- 생성 ----------

    @Test void createsPendingRequestWithSlotsHistoryAndDeadline() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "14:00", "16:00")));
        assertEquals("PENDING", d.status());
        assertEquals("응답 대기", d.statusLabel());
        assertEquals(TODAY.atTime(9, 0).plusHours(48), d.responseDueAt(), "기한 = 요청 시각 + 48시간");
        assertEquals(List.of(1, 2), d.slots().stream().map(BookingRequests.SlotView::rank).toList());
        assertEquals(List.of("OPEN", "OPEN"), d.slots().stream().map(BookingRequests.SlotView::status).toList());
        assertEquals(MON.atTime(10, 0), d.slots().getFirst().startsAt());
        assertEquals("서울특별시", d.sidoName());
        assertEquals("010-2222-3333", d.contactPhone());
        assertNull(d.instructorContact(), "대기 중에는 강사 연락처 없음(결정 009)");
        assertNull(d.slots().getFirst().nowAvailable(), "섭외자 화면에는 가능 여부 표시 없음");
        assertEquals(TODAY.atTime(9, 0), d.createdAt());
        assertEquals(List.of("REQUEST:null→PENDING:null:CLIENT#3", "SLOT:null→OPEN:null:CLIENT#3", "SLOT:null→OPEN:null:CLIENT#3"), history());
    }

    /** 결정 021 D·E: 설정값이 1이면 희망 일정 2개는 400이고 아무것도 쓰지 않는다. 1개는 그대로 된다. */
    @Test void onePreferredSlotPolicyRejectsASecondSlot() {
        meTeachesMondayAndTuesday();
        var one = new BookingPolicy(Duration.ofHours(48), 1, Duration.ofMinutes(30), 3, 90, Duration.ofHours(1), 20);
        var r = new BookingRequests(jdbc, one, clock, CATALOG, profiles, schedules, transactions);
        var e = assertThrows(ResponseStatusException.class, () -> r.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "14:00", "16:00"))));
        assertEquals(400, e.getStatusCode().value());
        assertEquals("희망 일정은 1개까지 고를 수 있습니다.", e.getReason());
        assertEquals(List.of(0L, 0L, 0L), List.of(countRequests(), countSlots(), countHistory()), "400 이면 아무것도 쓰지 않음");
        var d = r.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        assertEquals(List.of(1), d.slots().stream().map(BookingRequests.SlotView::rank).toList());
        assertEquals(MON.atTime(10, 0).isBefore(TODAY.atTime(9, 0).plusHours(48)) ? MON.atTime(10, 0) : TODAY.atTime(9, 0).plusHours(48),
                d.responseDueAt(), "기한 규칙은 그대로: min(요청 + 48시간, 희망 일정 시작)");
    }

    @Test void deadlineNeverPassesTheEarliestSlot() {
        meTeachesMondayAndTuesday();
        var longWait = new BookingPolicy(Duration.ofDays(30), 3, Duration.ofMinutes(30), 3, 90, Duration.ofHours(1), 20);
        var r = new BookingRequests(jdbc, longWait, clock, CATALOG, profiles, schedules, transactions);
        var d = r.create(CLIENT, req(ME, slot(TUE, "09:00", "10:00"), slot(MON, "15:00", "16:00")));
        assertEquals(MON.atTime(15, 0), d.responseDueAt(), "기한 = min(요청 + 30일, 가장 이른 희망 일정 시작)");
    }

    @Test void everyUnavailableSlotIsReportedWithReasonAndNothingIsWritten() {
        meTeachesMondayAndTuesday();
        booking(ME, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", TUE.atTime(9, 0), TUE.atTime(10, 0), "병원"));
        long before = countRequests(), slotsBefore = countSlots(), historyBefore = countHistory();
        var e = conflict(() -> requests.create(CLIENT, req(ME, slot(MON, "10:30", "11:00"), slot(MON, "12:00", "12:30"), slot(MON, "17:30", "18:30"))));
        assertEquals("선택한 희망 일정 중 요청할 수 없는 시간이 있습니다. 강사 일정을 다시 확인하세요.", e.getMessage());
        assertEquals(List.of("1:OTHER_SCHEDULE:다른 일정 있음", "2:TRAVEL_BUFFER:이동 여유 시간에 걸림", "3:OUTSIDE_HOURS:가능 시간 밖"),
                e.conflicts.stream().map(p -> (BookingRequests.SlotProblem) p).map(p -> p.rank() + ":" + p.code() + ":" + p.reason()).toList());
        var personal = conflict(() -> requests.create(CLIENT, req(ME, slot(TUE, "11:00", "12:00"), slot(TUE, "09:30", "10:30"))));
        assertEquals(List.of("2:OTHER_SCHEDULE:다른 일정 있음"), personal.conflicts.stream().map(p -> (BookingRequests.SlotProblem) p)
                .map(p -> p.rank() + ":" + p.code() + ":" + p.reason()).toList(), "가능한 일정이 섞여 있어도 안 되는 것만, 개인 일정인지는 숨김");
        var lead = conflict(() -> requests.create(CLIENT, req(ME, slot(TODAY.plusDays(2), "10:00", "11:00"))));
        assertEquals("LEAD_TIME", ((BookingRequests.SlotProblem) lead.conflicts.getFirst()).code());
        assertEquals(List.of(before, slotsBefore, historyBefore), List.of(countRequests(), countSlots(), countHistory()), "409 면 아무것도 쓰지 않음");
        assertFalse(e.conflicts.toString().contains("병원"));
    }

    @Test void touchingAndBufferBoundariesFollowDecision004() {
        meTeachesMondayAndTuesday();
        booking(ME, MON.atTime(10, 0), MON.atTime(12, 0), "CONFIRMED");
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", TUE.atTime(9, 0), TUE.atTime(10, 0), null));
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("EXTERNAL_LECTURE", TUE.atTime(15, 0), TUE.atTime(16, 0), null));
        assertEquals(409, status(() -> requests.create(CLIENT, req(ME, slot(MON, "12:00", "12:29")))), "확정 강의 뒤 30분 안");
        assertEquals(409, status(() -> requests.create(CLIENT, req(ME, slot(MON, "09:01", "09:31")))), "확정 강의 앞 30분에 1분 걸림");
        assertEquals(409, status(() -> requests.create(CLIENT, req(ME, slot(TUE, "16:00", "16:29")))), "외부 강의도 여유 있음");
        var ok = requests.create(CLIENT, req(ME, slot(MON, "12:30", "13:00"), slot(MON, "09:00", "09:30"), slot(TUE, "10:00", "11:00")));
        assertEquals("PENDING", ok.status(), "여유 끝·시작에 맞닿음, 개인 일정 끝에 맞닿음(여유 없음)은 가능");
    }

    @Test void pendingRequestsDoNotHoldTheTime() {
        meTeachesMondayAndTuesday();
        var first = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        var second = requests.create(OTHER, req(ME, slot(MON, "10:00", "12:00")));
        assertEquals(List.of("PENDING", "PENDING"), List.of(first.status(), second.status()), "결정 005 D4: 대기 요청은 시간을 잡지 않음");
        assertEquals(1, schedules.publicCalendar(ME, MON, MON).days().getFirst().windows().size(), "달력도 그대로");
    }

    @Test void oneClientHasAtMostOnePendingRequestPerInstructor() {
        meTeachesMondayAndTuesday();
        var first = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        var dup = conflict(() -> requests.create(CLIENT, req(ME, slot(TUE, "10:00", "12:00"))));
        assertEquals(new BookingRequests.PendingExists(first.id()), dup.conflicts.getFirst());
        long other = instructor(MON_9_18);
        assertEquals("PENDING", requests.create(CLIENT, req(other, slot(MON, "10:00", "12:00"))).status(), "다른 강사에게는 가능");
        requests.cancel(CLIENT, first.id());
        assertEquals("PENDING", requests.create(CLIENT, req(ME, slot(TUE, "10:00", "12:00"))).status(), "취소 뒤에는 다시 가능");
    }

    @Test void overduePendingRequestIsExpiredWhenTouched() {
        meTeachesMondayAndTuesday();
        var old = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "10:00", "12:00")));
        advance(Duration.ofHours(48));
        var fresh = requests.create(CLIENT, req(ME, slot(TUE, "13:00", "14:00")));
        assertEquals("EXPIRED", requestStatus(old.id()), "기한 = 지금이면 만료로 보고 새 요청을 받음");
        assertEquals(List.of("RELEASED", "RELEASED"), slotStatuses(old.id()));
        assertEquals(List.of("REQUEST:PENDING→EXPIRED:RESPONSE_DEADLINE:SYSTEM", "SLOT:OPEN→RELEASED:REQUEST_EXPIRED:SYSTEM",
                "SLOT:OPEN→RELEASED:REQUEST_EXPIRED:SYSTEM"), history().subList(3, 6));
        advance(Duration.ofHours(48).plusSeconds(1));
        var e = assertThrows(ResponseStatusException.class, () -> requests.cancel(CLIENT, fresh.id()));
        assertEquals(409, e.getStatusCode().value());
        assertEquals("응답 기한이 지나 만료된 요청입니다.", e.getReason());
        assertEquals("EXPIRED", requestStatus(fresh.id()), "취소 대신 만료가 남음(409 를 돌려줘도 만료는 저장)");
    }

    @Test void invalidRequestInputIsRejectedWithoutWriting() {
        meTeachesMondayAndTuesday();
        becomeInstructor(OTHER);
        var good = req(ME, slot(MON, "10:00", "12:00"));
        var cases = new LinkedHashMap<String, BookingRequests.Input>();
        cases.put("강사 없음", new BookingRequests.Input(null, good.orgName(), good.contactName(), good.contactPhone(), good.topic(), null, good.audience(), 40, "SEOUL", "중구", "주소", null, good.slots()));
        cases.put("기관명 빈칸", new BookingRequests.Input(ME, " ", good.contactName(), good.contactPhone(), good.topic(), null, good.audience(), 40, "SEOUL", "중구", "주소", null, good.slots()));
        cases.put("전화 형식", new BookingRequests.Input(ME, "기관", "담당", "전화번호", good.topic(), null, good.audience(), 40, "SEOUL", "중구", "주소", null, good.slots()));
        cases.put("인원 0", new BookingRequests.Input(ME, "기관", "담당", "010-1111-2222", good.topic(), null, good.audience(), 0, "SEOUL", "중구", "주소", null, good.slots()));
        cases.put("시/도 한글", new BookingRequests.Input(ME, "기관", "담당", "010-1111-2222", good.topic(), null, good.audience(), 40, "서울", "중구", "주소", null, good.slots()));
        cases.put("시/군/구 빈칸", new BookingRequests.Input(ME, "기관", "담당", "010-1111-2222", good.topic(), null, good.audience(), 40, "SEOUL", "", "주소", null, good.slots()));
        cases.put("예산 음수", new BookingRequests.Input(ME, "기관", "담당", "010-1111-2222", good.topic(), null, good.audience(), 40, "SEOUL", "중구", "주소", -1, good.slots()));
        cases.put("요청 사항 2001자", new BookingRequests.Input(ME, "기관", "담당", "010-1111-2222", good.topic(), "가".repeat(2001), good.audience(), 40, "SEOUL", "중구", "주소", null, good.slots()));
        cases.put("희망 일정 없음", req(ME));
        cases.put("희망 일정 4개", req(ME, slot(MON, "09:00", "10:00"), slot(MON, "10:00", "11:00"), slot(MON, "11:00", "12:00"), slot(MON, "13:00", "14:00")));
        cases.put("희망 일정끼리 겹침", req(ME, slot(MON, "09:00", "11:00"), slot(MON, "10:30", "12:00")));
        cases.put("종료가 시작보다 이름", req(ME, slot(MON, "12:00", "12:00")));
        cases.put("초 단위", req(ME, new BookingRequests.SlotInput(MON.atTime(10, 0, 30), MON.atTime(11, 0))));
        cases.put("시각 빠짐", req(ME, new BookingRequests.SlotInput(MON.atTime(10, 0), null)));
        cases.put("자기 자신", req(OTHER, slot(MON, "10:00", "11:00")));
        long before = countRequests();
        for (var c : cases.entrySet()) {
            long user = c.getKey().equals("자기 자신") ? OTHER : CLIENT;
            var e = assertThrows(ResponseStatusException.class, () -> requests.create(user, c.getValue()), c.getKey());
            assertEquals(400, e.getStatusCode().value(), c.getKey());
            assertNotNull(e.getReason(), c.getKey());
        }
        assertEquals("희망 일정 1순위와 2순위가 겹칩니다.", assertThrows(ResponseStatusException.class,
                () -> requests.create(CLIENT, cases.get("희망 일정끼리 겹침"))).getReason());
        assertEquals(404, status(() -> requests.create(CLIENT, req(ADMIN, slot(MON, "10:00", "11:00")))), "프로필 없는 사용자");
        assertEquals(404, status(() -> requests.create(CLIENT, req(999, slot(MON, "10:00", "11:00")))), "없는 사용자");
        assertEquals(before, countRequests());
        assertEquals("PENDING", requests.create(CLIENT, req(ME, slot(MON, "09:00", "10:00"), slot(MON, "10:00", "11:00"))).status(), "맞닿은 희망 일정은 가능");
    }

    // ---------- 취소 ----------

    @Test void clientCancelsOnlyOwnPendingRequest() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "10:00", "12:00")));
        assertEquals(404, status(() -> requests.cancel(OTHER, d.id())), "남의 요청은 없는 것처럼");
        assertEquals(404, status(() -> requests.cancel(ME, d.id())), "강사는 취소가 아니라 거절(6a)");
        var cancelled = requests.cancel(CLIENT, d.id());
        assertEquals(List.of("CANCELLED_BY_CLIENT", "취소"), List.of(cancelled.status(), cancelled.statusLabel()));
        assertEquals(List.of("RELEASED", "RELEASED"), slotStatuses(d.id()));
        assertNull(cancelled.respondedAt(), "강사 응답 시각은 비워 둠");
        assertEquals(List.of("REQUEST:PENDING→CANCELLED_BY_CLIENT:null:CLIENT#3", "SLOT:OPEN→RELEASED:REQUEST_CANCELLED:CLIENT#3",
                "SLOT:OPEN→RELEASED:REQUEST_CANCELLED:CLIENT#3"), history().subList(3, 6));
        var again = assertThrows(ResponseStatusException.class, () -> requests.cancel(CLIENT, d.id()));
        assertEquals(409, again.getStatusCode().value());
        assertEquals("이미 '취소' 상태인 요청은 취소할 수 없습니다.", again.getReason());
        assertEquals(6, countHistory(), "실패한 취소는 이력을 남기지 않음");
    }

    @Test void cancelWaitsForTheInstructorLock() throws Exception {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        var tx = InstructorLock.readCommitted(transactions);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> tx.executeWithoutResult(s -> {
                InstructorLock.lock(jdbc, ME);
                locked.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            var cancel = pool.submit(() -> requests.cancel(CLIENT, d.id()));
            assertThrows(TimeoutException.class, () -> cancel.get(500, TimeUnit.MILLISECONDS), "강사 행이 잠긴 동안은 끝나지 않음");
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            assertEquals("CANCELLED_BY_CLIENT", cancel.get(5, TimeUnit.SECONDS).status());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    // ---------- 조회와 공개 범위 ----------

    @Test void sentListIsNewestFirstWithStatusFilterAndCursor() {
        meTeachesMondayAndTuesday();
        var paged = new BookingRequests(jdbc, THREE_PER_PAGE, clock, CATALOG, profiles, schedules, transactions);
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 4; i++) ids.add(paged.create(CLIENT, req(instructor(MON_9_18), slot(MON, "10:00", "11:00"))).id());
        paged.cancel(CLIENT, ids.get(1));
        var first = paged.sent(CLIENT, null, null);
        assertEquals(List.of(ids.get(3), ids.get(2), ids.get(1)), first.items().stream().map(BookingRequests.Summary::id).toList());
        assertEquals(ids.get(1), first.nextCursor());
        var second = paged.sent(CLIENT, null, first.nextCursor());
        assertEquals(List.of(ids.get(0)), second.items().stream().map(BookingRequests.Summary::id).toList());
        assertNull(second.nextCursor());
        assertEquals(List.of(ids.get(1)), paged.sent(CLIENT, "CANCELLED_BY_CLIENT", null).items().stream().map(BookingRequests.Summary::id).toList());
        assertEquals(List.of(), paged.sent(OTHER, null, null).items(), "남의 요청 안 보임");
        assertEquals(400, status(() -> paged.sent(CLIENT, "DONE", null)));
        var summary = first.items().getFirst();
        assertEquals(List.of("응답 대기", "모이면시청", 1), List.of(summary.statusLabel(), summary.orgName(), summary.slots().size()));
    }

    @Test void inboxShowsRequesterContactAndWhetherEachSlotIsStillFree() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "10:00", "12:00")));
        var other = requests.create(OTHER, req(ME, slot(MON, "13:00", "14:00")));
        requests.cancel(OTHER, other.id());
        var pending = requests.received(ME, "PENDING", null);
        assertEquals(List.of(d.id()), pending.items().stream().map(BookingRequests.Summary::id).toList());
        assertEquals(List.of(true, true), pending.items().getFirst().slots().stream().map(BookingRequests.SlotView::nowAvailable).toList());
        // 강사가 요청 뒤에 개인 일정을 넣어도 요청은 그대로, 요청함에 "지금은 불가"(결정 007 D13)
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("PERSONAL", MON.atTime(11, 0), MON.atTime(13, 0), null));
        var detail = requests.instructorDetail(ME, d.id());
        assertEquals("PENDING", detail.status());
        assertEquals(Arrays.asList(false, true), detail.slots().stream().map(BookingRequests.SlotView::nowAvailable).toList());
        assertEquals("다른 일정 있음", detail.slots().getFirst().unavailableReason());
        assertEquals(List.of("010-2222-3333", "김담당"), List.of(detail.contactPhone(), detail.contactName()), "섭외자 연락처는 요청 즉시(결정 009 D16)");
        assertEquals(List.of(other.id()), requests.received(ME, "PAST", null).items().stream().map(BookingRequests.Summary::id).toList());
        assertNull(requests.received(ME, "PAST", null).items().getFirst().slots().getFirst().nowAvailable(), "끝난 요청은 계산 안 함");
        assertEquals(List.of(), requests.received(ME, "ACCEPTED", null).items());
        assertEquals(400, status(() -> requests.received(ME, "ALL", null)));
        assertEquals(404, status(() -> requests.instructorDetail(OTHER, d.id())));
        assertEquals(List.of(), requests.received(CLIENT, "PENDING", null).items(), "강사가 아니면 빈 목록");
    }

    @Test void instructorContactIsShownOnlyToTheClientOfAnAcceptedRequest() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        assertNull(requests.clientDetail(CLIENT, d.id()).instructorContact());
        assertFalse(requests.clientDetail(CLIENT, d.id()).toString().contains("teacher@example.test"));
        // 수락(6a)이 아직 없으므로 상태만 직접 바꿔 공개 조건을 확인한다.
        jdbc.sql("UPDATE booking_requests SET status = 'ACCEPTED', responded_at = :now WHERE id = :id")
                .param("now", TODAY.atTime(10, 0)).param("id", d.id()).update();
        assertEquals(new InstructorProfiles.Contact("010-1234-5678", "teacher@example.test"), requests.clientDetail(CLIENT, d.id()).instructorContact());
        assertEquals(404, status(() -> requests.clientDetail(OTHER, d.id())));
        assertNull(requests.instructorDetail(ME, d.id()).instructorContact());
    }
}
