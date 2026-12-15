package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 6b 만료·완료 스케줄러와 이력 불변식 (요구서 7장 "상태와 이력", 결정 005 D6, 011 D17).
 * H2(InstructorServiceH2Test)와 MySQL(MySqlBookingInstructorIT)에서 같이 돈다. 수락과의 경합은 MySqlBookingRaceIT.
 */
abstract class BookingSweepScenarios extends BookingResponseScenarios {
    BookingSweeper sweeper;

    @BeforeEach void setUpSweeper() {
        sweeper = new BookingSweeper(jdbc, POLICY, requests, transactions, 2);   // 묶음 2건: 여러 묶음 처리까지 확인
    }

    void at(LocalDateTime t) { clock.instant = t.atZone(SEOUL).toInstant(); }

    @Test void sweepExpiresExactlyTheOverdueRequests() {
        meTeachesMondayAndTuesday();
        var first = requests.create(CLIENT, req(ME, slot(MON, "10:00", "11:00"), slot(TUE, "10:00", "11:00")));
        advance(Duration.ofHours(1));
        var second = requests.create(client(), req(ME, slot(MON, "13:00", "14:00")));
        var accepted = requests.create(client(), req(ME, slot(TUE, "15:00", "16:00")));
        accept(accepted, 1);
        at(first.responseDueAt().minusSeconds(1));
        assertEquals(new BookingSweeper.Result(0, 0, 0), sweeper.sweep(), "기한 1초 전");
        at(first.responseDueAt());
        int before = history().size();
        assertEquals(new BookingSweeper.Result(1, 0, 0), sweeper.sweep(), "기한 = 지금이면 만료");
        assertEquals(List.of("EXPIRED", "PENDING", "ACCEPTED"), List.of(requestStatus(first.id()), requestStatus(second.id()), requestStatus(accepted.id())));
        assertEquals(List.of("REQUEST:PENDING→EXPIRED:RESPONSE_DEADLINE:SYSTEM", "SLOT:OPEN→RELEASED:REQUEST_EXPIRED:SYSTEM",
                "SLOT:OPEN→RELEASED:REQUEST_EXPIRED:SYSTEM"), historySince(before));
        assertEquals("응답 기한이 지났습니다.", requests.clientDetail(CLIENT, first.id()).statusReason());
        at(second.responseDueAt());
        assertEquals(new BookingSweeper.Result(1, 0, 0), sweeper.sweep());
        assertEquals(new BookingSweeper.Result(0, 0, 0), sweeper.sweep(), "다시 돌려도 아무것도 안 함");
        BookingInvariants.assertHistoryMatchesState(jdbc);
    }

    @Test void oneSweepHandlesMoreThanOneBatch() {
        meTeachesMondayAndTuesday();
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 5; i++) ids.add(requests.create(client(), req(ME, slot(MON, "10:00", "11:00"))).id());
        advance(Duration.ofHours(48));
        assertEquals(new BookingSweeper.Result(5, 0, 0), sweeper.sweep(), "묶음 2건 × 3번");
        for (long id : ids) assertEquals("EXPIRED", requestStatus(id));
        BookingInvariants.assertHistoryMatchesState(jdbc);
    }

    @Test void sweepCompletesLecturesOneHourAfterTheyEnd() {
        meTeachesMondayAndTuesday();
        var d = accept(requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"))), 1);
        var other = accept(requests.create(client(), req(ME, slot(TUE, "10:00", "12:00"))), 1);
        at(MON.atTime(12, 59, 59));
        assertEquals(new BookingSweeper.Result(0, 0, 0), sweeper.sweep(), "종료 + 1시간 전");
        at(MON.atTime(13, 0));
        int before = history().size();
        assertEquals(new BookingSweeper.Result(0, 1, 0), sweeper.sweep());
        var done = requests.clientDetail(CLIENT, d.id());
        assertEquals(List.of("ACCEPTED", "COMPLETED"), List.of(done.status(), done.booking().status()), "요청은 확정 그대로, 확정 일정만 완료");
        assertEquals(MON.atTime(13, 0), jdbc.sql("SELECT completed_at FROM bookings WHERE id = :id").param("id", d.booking().id()).query(LocalDateTime.class).single());
        assertEquals(List.of("BOOKING:CONFIRMED→COMPLETED:LECTURE_ENDED:SYSTEM"), historySince(before));
        assertEquals("CONFIRMED", requests.clientDetail(other.clientId(), other.id()).booking().status());
        assertEquals(new InstructorProfiles.Contact("010-1234-5678", "teacher@example.test"), done.instructorContact(), "완료 뒤에도 연락처 유지");
        assertEquals(new BookingSweeper.Result(0, 0, 0), sweeper.sweep());
        BookingInvariants.assertHistoryMatchesState(jdbc);
    }

    /** 요구서 7장: 상태가 바뀔 때마다 이력 행이 정확히 1개씩. 모든 전이를 한 번씩 거친다. */
    @Test void everyStateChangeLeavesExactlyOneHistoryRow() {
        meTeachesMondayAndTuesday();
        long b = client(), c = client(), e = client(), f = client();
        var accepted = requests.create(CLIENT, req(ME, slot(MON, "10:00", "12:00"), slot(TUE, "09:00", "10:00")));
        var closed = requests.create(b, req(ME, slot(MON, "11:00", "12:00")));
        var partly = requests.create(c, req(ME, slot(MON, "11:30", "12:30"), slot(TUE, "15:00", "16:00")));
        var declined = requests.create(e, req(ME, slot(TUE, "13:00", "14:00")));
        var cancelled = requests.create(f, req(ME, slot(TUE, "16:30", "17:00")));
        accept(accepted, 1);
        responses.decline(ME, declined.id(), new BookingResponses.DeclineInput("OTHER", null));
        requests.cancel(f, cancelled.id());
        advance(Duration.ofHours(48));
        assertEquals(1, sweeper.sweep().expired(), "partly 만 대기로 남아 있다가 만료");
        at(MON.atTime(13, 0));
        assertEquals(1, sweeper.sweep().completed());
        assertEquals(List.of("ACCEPTED", "CLOSED_BY_CONFLICT", "EXPIRED", "DECLINED", "CANCELLED_BY_CLIENT"),
                List.of(requestStatus(accepted.id()), requestStatus(closed.id()), requestStatus(partly.id()), requestStatus(declined.id()), requestStatus(cancelled.id())));
        // 엔티티 = 요청 5 + 희망 일정 7 + 확정 1. 전이 = 생성 13 + 요청 끝 상태 5 + 희망 일정 끝 상태 7 + 확정 완료 1 = 26
        assertEquals(26, BookingInvariants.assertHistoryMatchesState(jdbc));
    }
}
