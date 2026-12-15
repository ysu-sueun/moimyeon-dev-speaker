package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 6a 수락·거절·자동 마감 시나리오 (요구서 6-3·6-4·6-5, 7장 "상태와 이력", 결정 006·007·010·015).
 * H2(InstructorServiceH2Test)와 MySQL(MySqlBookingInstructorIT)에서 같이 돈다. 동시 수락 경합은 6b(MySQL).
 */
abstract class BookingResponseScenarios extends BookingRequestScenarios {
    BookingResponses responses;
    long nextClient = 500;

    @BeforeEach void setUpResponses() {
        responses = new BookingResponses(jdbc, POLICY, schedules, requests, transactions);
    }

    long client() {
        long id = nextClient++;
        jdbc.sql("INSERT INTO users(id,email,password_hash,name,phone,role) VALUES(:id,:e,'test-only',:n,'010-0000-0000','USER')")
                .param("id", id).param("e", "c" + id + "@example.test").param("n", "섭외자" + id).update();
        return id;
    }
    long slotId(BookingRequests.Detail d, int rank) { return d.slots().get(rank - 1).id(); }
    BookingRequests.Detail accept(BookingRequests.Detail d, int rank) {
        return responses.accept(ME, d.id(), new BookingResponses.AcceptInput(slotId(d, rank)));
    }
    long bookings() { return jdbc.sql("SELECT COUNT(*) FROM bookings").query(Long.class).single(); }
    List<String> historySince(int from) { var h = history(); return h.subList(from, h.size()); }

    // ---------- 수락 ----------

    @Test void acceptingRankTwoConfirmsOneBookingAndReleasesTheOtherSlots() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "09:00", "10:00"), slot(MON, "14:00", "16:00"), slot(TUE, "10:00", "11:00")));
        int before = history().size();
        advance(Duration.ofHours(1));
        var accepted = accept(d, 2);
        assertEquals(List.of("ACCEPTED", "확정"), List.of(accepted.status(), accepted.statusLabel()));
        assertNull(accepted.statusReason());
        assertEquals(TODAY.atTime(10, 0), accepted.respondedAt());
        assertEquals(List.of("RELEASED", "SELECTED", "RELEASED"), slotStatuses(d.id()));
        assertEquals(1, bookings(), "확정은 1건");
        assertEquals(new InstructorSchedules.BookingView(accepted.booking().id(), MON.atTime(14, 0), MON.atTime(16, 0), "CONFIRMED"), accepted.booking());
        assertEquals(List.of("BOOKING:null→CONFIRMED:null:INSTRUCTOR#1", "REQUEST:PENDING→ACCEPTED:null:INSTRUCTOR#1",
                "SLOT:OPEN→SELECTED:null:INSTRUCTOR#1", "SLOT:OPEN→RELEASED:OTHER_SLOT_SELECTED:INSTRUCTOR#1",
                "SLOT:OPEN→RELEASED:OTHER_SLOT_SELECTED:INSTRUCTOR#1"), historySince(before));
        // 강사 캘린더에 자동 기록, 공개 달력은 이동 여유까지 빠짐
        assertEquals(List.of(accepted.booking().id()), schedules.ownCalendar(ME, MON, MON).bookings().stream().map(InstructorSchedules.BookingView::id).toList());
        assertEquals(List.of(new InstructorSchedules.Window("09:00", "13:30"), new InstructorSchedules.Window("16:30", "18:00")),
                schedules.publicCalendar(ME, MON, MON).days().getFirst().windows());
        // 확정되면 섭외자에게 강사 연락처(결정 009), 강사 화면에는 없음
        assertEquals(new InstructorProfiles.Contact("010-1234-5678", "teacher@example.test"), requests.clientDetail(CLIENT, d.id()).instructorContact());
        assertNull(accepted.instructorContact());
        assertEquals(List.of(d.id()), requests.received(ME, "ACCEPTED", null).items().stream().map(BookingRequests.Summary::id).toList());
        assertEquals(409, status(() -> requests.create(client(), req(ME, slot(MON, "15:00", "16:00")))), "확정된 시간으로 새 요청 409");
    }

    @Test void acceptingClosesOverlappingSlotsOfOtherPendingRequests() {
        meTeachesMondayAndTuesday();
        long b = client(), c = client(), e = client(), f = client();
        var a = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00")));
        var partly = requests.create(b, req(ME, slot(MON, "11:00", "12:00"), slot(TUE, "10:00", "11:00")));
        var inBuffer = requests.create(c, req(ME, slot(MON, "12:15", "13:00")));
        var touching = requests.create(e, req(ME, slot(MON, "12:30", "13:00"), slot(MON, "09:00", "09:30")));
        var elsewhere = requests.create(f, req(ME, slot(TUE, "10:00", "11:00")));
        int before = history().size();
        accept(a, 1);
        assertEquals("PENDING", requestStatus(partly.id()), "결정 007 D11: 남은 희망 일정이 있으면 요청 유지");
        assertEquals(List.of("CLOSED_BY_CONFLICT", "OPEN"), slotStatuses(partly.id()));
        assertEquals("CLOSED_BY_CONFLICT", requestStatus(inBuffer.id()), "이동 여유에 걸린 일정뿐이면 요청 마감");
        assertEquals(List.of("CLOSED_BY_CONFLICT"), slotStatuses(inBuffer.id()));
        assertEquals("PENDING", requestStatus(touching.id()), "여유 끝·시작에 맞닿은 일정은 그대로");
        assertEquals(List.of("OPEN", "OPEN"), slotStatuses(touching.id()));
        assertEquals("PENDING", requestStatus(elsewhere.id()));
        String why = "CONFIRMED_REQUEST:" + a.id();
        var auto = historySince(before).stream().filter(h -> h.contains("SYSTEM")).toList();
        assertEquals(List.of("SLOT:OPEN→CLOSED_BY_CONFLICT:" + why + ":SYSTEM", "SLOT:OPEN→CLOSED_BY_CONFLICT:" + why + ":SYSTEM",
                "REQUEST:PENDING→CLOSED_BY_CONFLICT:" + why + ":SYSTEM"), auto, "어느 요청의 확정 때문인지 사유로 남김");
        var closed = requests.clientDetail(c, inBuffer.id());
        assertEquals(List.of("자동 마감", "강사가 같은 시간의 다른 강의를 확정했습니다."), List.of(closed.statusLabel(), closed.statusReason()));
        assertNull(closed.instructorContact());
        assertNull(closed.booking());
        assertFalse(closed.toString().contains("CONFIRMED_REQUEST"), "섭외자는 어느 요청의 확정 때문인지 모름(결정 007)");
        // 마감된 희망 일정으로는 수락 불가, 남은 희망 일정으로는 가능
        var e1 = assertThrows(ResponseStatusException.class, () -> accept(partly, 1));
        assertEquals("이 희망 일정은 다른 강의 확정으로 마감되었습니다. 다른 희망 일정을 고르세요.", e1.getReason());
        assertEquals("ACCEPTED", accept(partly, 2).status());
        assertEquals("CLOSED_BY_CONFLICT", requestStatus(elsewhere.id()), "TUE 10~11 확정으로 같은 시간 요청 마감");
    }

    @Test void acceptRechecksTheTimeAndWritesNothingWhenItIsGone() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00"), slot(TUE, "10:00", "11:00")));
        schedules.addBlock(ME, new InstructorSchedules.BlockInput("EXTERNAL_LECTURE", MON.atTime(11, 0), MON.atTime(12, 0), "다른 기관"));
        schedules.replaceRules(ME, List.of(rule(1, "09:00", "18:00"), rule(2, "13:00", "18:00")));
        int before = history().size();
        var e = conflict(() -> accept(d, 1));
        assertEquals("이 시간은 지금 수락할 수 없습니다: 이동 여유 시간에 걸림. 거절하거나 다른 희망 일정을 고르세요.", e.getMessage());
        var item = (BookingResponses.SlotUnavailable) e.conflicts.getFirst();
        assertEquals(List.of(1, "TRAVEL_BUFFER"), List.of(item.rank(), item.code()));
        assertEquals("OUTSIDE_HOURS", ((BookingResponses.SlotUnavailable) conflict(() -> accept(d, 2)).conflicts.getFirst()).code());
        assertEquals(List.of(0L, "PENDING", List.of("OPEN", "OPEN")), List.of(bookings(), requestStatus(d.id()), slotStatuses(d.id())));
        assertEquals(before, history().size(), "409 면 아무것도 쓰지 않음");
        assertEquals(Arrays.asList(false, false), requests.instructorDetail(ME, d.id()).slots().stream().map(BookingRequests.SlotView::nowAvailable).toList(),
                "요청함 표시와 수락 검사가 같은 답");
    }

    @Test void leadTimeIsARequestRuleNotAnAcceptRule() {
        meTeachesMondayAndTuesday();
        schedules.replaceRules(ME, List.of(rule(5, "09:00", "18:00")));
        LocalDate fri = TODAY.plusDays(3);
        assertEquals(DayOfWeek.FRIDAY, fri.getDayOfWeek());
        var d = requests.create(CLIENT, req(ME, slot(fri, "10:00", "11:00")));
        advance(Duration.ofHours(25));                                   // 1월 2일 10시: 강의까지 2일, 기한(3일 09시) 전
        assertEquals(409, status(() -> requests.create(client(), req(ME, slot(fri, "13:00", "14:00")))), "새 요청은 사전 일수 부족");
        assertEquals(Boolean.TRUE, requests.instructorDetail(ME, d.id()).slots().getFirst().nowAvailable(), "요청함은 '지금 가능'");
        assertEquals("ACCEPTED", accept(d, 1).status(), "결정 015 A: 수락에는 사전 일수를 적용하지 않음");
    }

    @Test void respondingAfterTheDeadlineExpiresTheRequest() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00")));
        var d2 = requests.create(client(), req(ME, slot(TUE, "10:00", "11:00")));
        advance(Duration.ofHours(48));
        var e = assertThrows(ResponseStatusException.class, () -> accept(d, 1));
        assertEquals(List.of(409, "응답 기한이 지나 만료된 요청입니다."), List.of(e.getStatusCode().value(), e.getReason()));
        assertEquals(List.of("EXPIRED", 0L), List.of(requestStatus(d.id()), bookings()), "409 를 돌려줘도 만료는 저장");
        var e2 = assertThrows(ResponseStatusException.class, () -> responses.decline(ME, d2.id(), new BookingResponses.DeclineInput("SCHEDULE", null)));
        assertEquals("응답 기한이 지나 만료된 요청입니다.", e2.getReason());
        assertEquals("EXPIRED", requestStatus(d2.id()));
        assertEquals("응답 기한이 지났습니다.", requests.clientDetail(CLIENT, d.id()).statusReason());
    }

    @Test void acceptInputAndOwnershipAreChecked() {
        meTeachesMondayAndTuesday();
        becomeInstructor(OTHER);
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00")));
        var mine = requests.create(client(), req(ME, slot(TUE, "10:00", "11:00")));
        assertEquals(404, status(() -> responses.accept(OTHER, d.id(), new BookingResponses.AcceptInput(slotId(d, 1)))), "다른 강사");
        assertEquals(404, status(() -> responses.accept(CLIENT, d.id(), new BookingResponses.AcceptInput(slotId(d, 1)))), "섭외자");
        assertEquals(400, status(() -> responses.accept(ME, d.id(), new BookingResponses.AcceptInput(null))));
        assertEquals(400, status(() -> responses.accept(ME, d.id(), new BookingResponses.AcceptInput(slotId(mine, 1)))), "다른 요청의 희망 일정");
        assertEquals(400, status(() -> responses.accept(ME, d.id(), null)));
        accept(d, 1);
        var again = assertThrows(ResponseStatusException.class, () -> accept(d, 1));
        assertEquals("이미 '확정' 상태인 요청입니다.", again.getReason());
        requests.cancel(mine.clientId(), mine.id());
        assertEquals(409, status(() -> accept(mine, 1)), "취소된 요청");
        assertEquals(1, bookings());
    }

    @Test void acceptWaitsForTheInstructorLock() throws Exception {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00")));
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
            var accepting = pool.submit(() -> accept(d, 1));
            assertThrows(TimeoutException.class, () -> accepting.get(500, TimeUnit.MILLISECONDS), "강사 행이 잠긴 동안은 끝나지 않음");
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            assertEquals("ACCEPTED", accepting.get(5, TimeUnit.SECONDS).status());
        } finally { release.countDown(); pool.shutdownNow(); }
    }

    // ---------- 거절 ----------

    @Test void declineStoresTheReasonAndReleasesSlots() {
        meTeachesMondayAndTuesday();
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00"), slot(TUE, "10:00", "11:00")));
        int before = history().size();
        advance(Duration.ofMinutes(30));
        var declined = responses.decline(ME, d.id(), new BookingResponses.DeclineInput("SCHEDULE", "  그 주는 해외 출장입니다  "));
        assertEquals(List.of("DECLINED", "거절", "SCHEDULE", "그 주는 해외 출장입니다"),
                List.of(declined.status(), declined.statusLabel(), declined.declineReason(), declined.declineNote()));
        assertEquals(TODAY.atTime(9, 30), declined.respondedAt());
        assertEquals(List.of("RELEASED", "RELEASED"), slotStatuses(d.id()));
        assertEquals(List.of("REQUEST:PENDING→DECLINED:SCHEDULE:INSTRUCTOR#1", "SLOT:OPEN→RELEASED:REQUEST_DECLINED:INSTRUCTOR#1",
                "SLOT:OPEN→RELEASED:REQUEST_DECLINED:INSTRUCTOR#1"), historySince(before));
        var seen = requests.clientDetail(CLIENT, d.id());
        assertEquals("강사가 거절했습니다: 일정 불가", seen.statusReason());
        assertEquals("강사가 거절했습니다: 일정 불가", requests.sent(CLIENT, null, null).items().getFirst().statusReason());
        assertNull(seen.instructorContact());
        assertEquals(0, bookings());
        assertEquals(List.of(d.id()), requests.received(ME, "PAST", null).items().stream().map(BookingRequests.Summary::id).toList());
        assertEquals("이미 '거절' 상태인 요청입니다.", assertThrows(ResponseStatusException.class,
                () -> responses.decline(ME, d.id(), new BookingResponses.DeclineInput("OTHER", null))).getReason());
        assertEquals(409, status(() -> accept(d, 1)), "거절한 요청은 수락 불가");
        assertEquals("PENDING", requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00"))).status(), "거절 뒤 다시 요청 가능");
    }

    @Test void declineInputAndOwnershipAreChecked() {
        meTeachesMondayAndTuesday();
        becomeInstructor(OTHER);
        var d = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00")));
        for (var in : Arrays.asList(null, new BookingResponses.DeclineInput(null, null), new BookingResponses.DeclineInput(" ", null),
                new BookingResponses.DeclineInput("BUSY", null), new BookingResponses.DeclineInput("OTHER", "가".repeat(301))))
            assertEquals(400, status(() -> responses.decline(ME, d.id(), in)), String.valueOf(in));
        assertEquals(404, status(() -> responses.decline(OTHER, d.id(), new BookingResponses.DeclineInput("OTHER", null))));
        assertEquals(404, status(() -> responses.decline(CLIENT, d.id(), new BookingResponses.DeclineInput("OTHER", null))));
        assertEquals("PENDING", requestStatus(d.id()));
        var ok = responses.decline(ME, d.id(), new BookingResponses.DeclineInput("TOPIC_MISMATCH", " "));
        assertNull(ok.declineNote(), "빈 메모는 저장하지 않음");
        assertEquals("강사가 거절했습니다: 주제 불일치", ok.statusReason());
    }
}
