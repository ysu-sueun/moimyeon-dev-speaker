package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static kr.moimyeon.api.InstructorSchedule.BusyKind.*;
import static kr.moimyeon.api.InstructorSchedule.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

/** 일정 계산 규칙(결정 003·004·005)을 DB 없이 확인한다. 2030-01-01 은 화요일. */
class InstructorScheduleTest {
    static final LocalDate TODAY = LocalDate.of(2030, 1, 1);
    static final LocalDate MON = LocalDate.of(2030, 1, 7); // 오늘 + 6일, 사전 일수 3일을 넘김
    static final BookingPolicy POLICY = new BookingPolicy(Duration.ofHours(48), 3, Duration.ofMinutes(30), 3, 90, Duration.ofHours(1), 20);

    static InstructorSchedule.Rule rule(int weekday, String start, String end) {
        return new InstructorSchedule.Rule(weekday, LocalTime.parse(start), LocalTime.parse(end));
    }
    static TimeRange at(LocalDate d, String start, String end) {
        return new TimeRange(d.atTime(LocalTime.parse(start)), d.atTime(LocalTime.parse(end)));
    }
    static InstructorSchedule.Busy busy(InstructorSchedule.BusyKind kind, TimeRange range) { return new InstructorSchedule.Busy(kind, range); }
    static InstructorSchedule schedule(List<InstructorSchedule.Rule> rules, InstructorSchedule.Busy... busy) {
        return InstructorSchedule.of(rules, List.of(busy), POLICY, TODAY);
    }
    static final List<InstructorSchedule.Rule> MON_9_18 = List.of(rule(1, "09:00", "18:00"));

    @Test void bookingBlocksItselfAndThirtyMinutesOnEachSide() {
        var s = schedule(MON_9_18, busy(BOOKING, at(MON, "12:00", "14:00")));
        assertEquals(Optional.of(OTHER_SCHEDULE), s.check(at(MON, "13:00", "15:00")));
        assertEquals(Optional.of(TRAVEL_BUFFER), s.check(at(MON, "14:00", "15:00")), "끝난 직후는 이동 여유");
        assertEquals(Optional.of(TRAVEL_BUFFER), s.check(at(MON, "14:29", "15:00")));
        assertEquals(Optional.empty(), s.check(at(MON, "14:30", "16:00")), "여유 30분이 끝나는 시각은 가능(D2 맞닿음)");
        assertEquals(Optional.empty(), s.check(at(MON, "09:00", "11:30")), "여유 시작 시각에 끝나는 요청은 가능");
        assertEquals(Optional.of(TRAVEL_BUFFER), s.check(at(MON, "09:00", "11:31")));
    }

    @Test void externalLectureHasBufferButPersonalDoesNot() {
        var ext = schedule(MON_9_18, busy(EXTERNAL_LECTURE, at(MON, "12:00", "14:00")));
        assertEquals(Optional.of(TRAVEL_BUFFER), ext.check(at(MON, "14:00", "15:00")));
        var personal = schedule(MON_9_18, busy(PERSONAL, at(MON, "12:00", "14:00")));
        assertEquals(Optional.empty(), personal.check(at(MON, "14:00", "15:00")));
        assertEquals(Optional.empty(), personal.check(at(MON, "10:00", "12:00")));
        assertEquals(Optional.of(OTHER_SCHEDULE), personal.check(at(MON, "13:59", "15:00")));
    }

    @Test void requestMustFitInsideOneAvailabilityWindow() {
        var s = schedule(MON_9_18);
        assertEquals(Optional.empty(), s.check(at(MON, "16:00", "18:00")), "규칙 끝 시각까지는 가능");
        assertEquals(Optional.of(OUTSIDE_HOURS), s.check(at(MON, "17:00", "18:01")));
        assertEquals(Optional.of(OUTSIDE_HOURS), s.check(at(MON, "08:59", "10:00")));
        assertEquals(Optional.of(OUTSIDE_HOURS), s.check(at(MON.plusDays(1), "10:00", "11:00")), "화요일 규칙 없음");
        assertEquals(Optional.of(OUTSIDE_HOURS), s.check(new TimeRange(MON.atTime(17, 0), MON.plusDays(1).atTime(1, 0))), "자정을 넘는 요청");
    }

    @Test void touchingRulesAreMergedButOverlappingRulesAreReported() {
        var parts = List.of(rule(1, "13:00", "15:00"), rule(1, "09:00", "13:00"));
        assertEquals(List.of(rule(1, "09:00", "15:00")), InstructorSchedule.merge(parts));
        assertEquals(Optional.empty(), schedule(parts).check(at(MON, "12:00", "14:00")), "맞닿은 두 규칙에 걸친 요청");
        assertTrue(InstructorSchedule.overlapping(parts).isEmpty());
        assertTrue(InstructorSchedule.overlapping(List.of(rule(1, "09:00", "13:00"), rule(1, "12:59", "15:00"))).isPresent());
        assertTrue(InstructorSchedule.overlapping(List.of(rule(1, "09:00", "13:00"), rule(2, "10:00", "15:00"))).isEmpty(), "다른 요일");
    }

    @Test void leadDaysAndVisiblePeriod() {
        var everyDay = new ArrayList<InstructorSchedule.Rule>();
        for (int w = 1; w <= 7; w++) everyDay.add(rule(w, "09:00", "18:00"));
        var s = schedule(everyDay);
        assertEquals(Optional.of(LEAD_TIME), s.check(at(TODAY.plusDays(2), "10:00", "11:00")));
        assertEquals(Optional.empty(), s.check(at(TODAY.plusDays(3), "10:00", "11:00")), "오늘 + 3일부터 가능");
        assertEquals(Optional.empty(), s.check(at(TODAY.plusDays(89), "10:00", "11:00")), "공개 기간 마지막 날(오늘 + 89일)");
        assertEquals(Optional.of(OUTSIDE_HOURS), s.check(at(TODAY.plusDays(90), "10:00", "11:00")));
        assertEquals(List.of(), s.bookableWindows(TODAY.plusDays(2)));
        assertEquals(List.of(at(TODAY.plusDays(2), "09:00", "18:00")), s.openWindows(TODAY.plusDays(2)), "강사 본인 달력은 사전 일수와 무관");
    }

    @Test void windowsSubtractBusyTimeWithBuffers() {
        var s = schedule(List.of(rule(1, "09:00", "12:00"), rule(1, "13:00", "18:00")),
                busy(BOOKING, at(MON, "10:00", "11:00")),
                busy(PERSONAL, at(MON, "15:00", "16:00")),
                busy(EXTERNAL_LECTURE, at(MON, "17:45", "19:00")));
        assertEquals(List.of(at(MON, "09:00", "09:30"), at(MON, "11:30", "12:00"), at(MON, "13:00", "15:00"),
                at(MON, "16:00", "17:15")), s.bookableWindows(MON));
    }

    @Test void multiDayPersonalBlockClosesWholeDays() {
        var everyDay = new ArrayList<InstructorSchedule.Rule>();
        for (int w = 1; w <= 7; w++) everyDay.add(rule(w, "09:00", "18:00"));
        var s = schedule(everyDay, busy(PERSONAL, new TimeRange(MON.atStartOfDay(), MON.plusDays(3).atStartOfDay())));
        assertEquals(List.of(), s.bookableWindows(MON.plusDays(1)));
        assertEquals(Optional.of(OTHER_SCHEDULE), s.check(at(MON.plusDays(2), "09:00", "10:00")));
        assertEquals(List.of(at(MON.plusDays(3), "09:00", "18:00")), s.bookableWindows(MON.plusDays(3)));
    }

    /** check() 가 비어 있음 ⇔ bookableWindows 중 하나가 구간을 포함. 검색·달력·요청 검사가 어긋나지 않는다는 근거. */
    @Test void checkAgreesWithWindowsOnRandomSchedules() {
        var random = new Random(20301);
        int compared = 0;
        for (int round = 0; round < 300; round++) {
            var rules = new ArrayList<InstructorSchedule.Rule>();
            for (int i = 0; i < 1 + random.nextInt(3); i++) {
                int a = random.nextInt(80), b = a + 1 + random.nextInt(95 - a);
                rules.add(rule(1, quarter(a), quarter(b)));
            }
            var busy = new ArrayList<InstructorSchedule.Busy>();
            var kinds = InstructorSchedule.BusyKind.values();
            for (int i = 0; i < random.nextInt(5); i++) {
                int a = random.nextInt(94), len = 1 + random.nextInt(12);
                busy.add(busy(kinds[random.nextInt(3)], new TimeRange(MON.atStartOfDay().plusMinutes(15L * a),
                        MON.atStartOfDay().plusMinutes(15L * (a + len)))));
            }
            var s = InstructorSchedule.of(rules, busy, POLICY, TODAY);
            var windows = s.bookableWindows(MON);
            for (int a = 0; a < 96; a++) for (int len = 1; a + len <= 96 && len <= 16; len++) {
                var wanted = new TimeRange(MON.atStartOfDay().plusMinutes(15L * a), MON.atStartOfDay().plusMinutes(15L * (a + len)));
                boolean byWindows = windows.stream().anyMatch(w -> w.contains(wanted));
                assertEquals(byWindows, s.check(wanted).isEmpty(), () -> "rules=" + rules + " busy=" + busy + " wanted=" + wanted);
                compared++;
            }
        }
        assertTrue(compared > 300_000, "비교 횟수 " + compared);
    }

    static String quarter(int n) {
        return n >= 96 ? "23:59" : LocalTime.MIDNIGHT.plusMinutes(15L * n).toString();
    }
}
