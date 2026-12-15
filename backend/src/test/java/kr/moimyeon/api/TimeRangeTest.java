package kr.moimyeon.api;

import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 결정 004: 반열린 구간 [시작, 끝), 이동 여유는 양쪽. */
class TimeRangeTest {
    static TimeRange r(int startHour, int startMinute, int endHour, int endMinute) {
        return new TimeRange(LocalDateTime.of(2030, 3, 5, startHour, startMinute), LocalDateTime.of(2030, 3, 5, endHour, endMinute));
    }

    @Test void touchingRangesDoNotOverlap() {
        assertFalse(r(10,0,12,0).overlaps(r(12,0,14,0)));
        assertFalse(r(12,0,14,0).overlaps(r(10,0,12,0)));
    }

    @Test void partialContainedAndIdenticalRangesOverlapBothWays() {
        assertTrue(r(10,0,12,0).overlaps(r(11,59,13,0)));
        assertTrue(r(11,59,13,0).overlaps(r(10,0,12,0)));
        assertTrue(r(10,0,12,0).overlaps(r(10,30,11,0)));
        assertTrue(r(10,30,11,0).overlaps(r(10,0,12,0)));
        assertTrue(r(10,0,12,0).overlaps(r(10,0,12,0)));
    }

    @Test void separateRangesDoNotOverlap() {
        assertFalse(r(9,0,10,0).overlaps(r(10,1,11,0)));
    }

    @Test void travelBufferBoundaryIsExact() {
        TimeRange blocked = r(10,0,12,0).widen(Duration.ofMinutes(30));
        assertEquals(r(9,30,12,30), blocked);
        assertFalse(blocked.overlaps(r(12,30,14,0)), "여유 30분 뒤 정각 시작은 가능");
        assertTrue(blocked.overlaps(r(12,29,14,0)), "1분이라도 여유 안이면 불가");
        assertFalse(blocked.overlaps(r(8,0,9,30)), "여유 30분 앞 정각 종료는 가능");
        assertTrue(blocked.overlaps(r(8,0,9,31)));
    }

    @Test void zeroBufferKeepsRange() {
        assertEquals(r(10,0,12,0), r(10,0,12,0).widen(Duration.ZERO));
    }

    @Test void containsIncludesEqualBoundaries() {
        TimeRange available = r(9,0,18,0);
        assertTrue(available.contains(r(9,0,18,0)));
        assertTrue(available.contains(r(10,0,12,0)));
        assertFalse(available.contains(r(8,59,10,0)));
        assertFalse(available.contains(r(17,0,18,1)));
    }

    @Test void invalidRangesAndNegativeBufferAreRejected() {
        LocalDateTime t = LocalDateTime.of(2030, 3, 5, 10, 0);
        assertThrows(IllegalArgumentException.class, () -> new TimeRange(t, t));
        assertThrows(IllegalArgumentException.class, () -> new TimeRange(t, t.minusMinutes(1)));
        assertThrows(NullPointerException.class, () -> new TimeRange(null, t));
        assertThrows(IllegalArgumentException.class, () -> r(10,0,12,0).widen(Duration.ofMinutes(-1)));
    }
}
