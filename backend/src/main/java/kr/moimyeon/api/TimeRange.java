package kr.moimyeon.api;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 반열린 시간 구간 [start, end). 결정 004(D2): 맞닿는 두 구간(12:00 종료, 12:00 시작)은 겹치지 않는다.
 * 이전 RankedAllocator.Session.overlaps 의 규칙을 그대로 옮겼다.
 */
record TimeRange(LocalDateTime start, LocalDateTime end) {
    TimeRange {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (!end.isAfter(start)) throw new IllegalArgumentException("end must be after start: " + start + " ~ " + end);
    }

    boolean overlaps(TimeRange other) {
        return start.isBefore(other.end) && other.start.isBefore(end);
    }

    /** other 가 이 구간 안에 완전히 들어오는지. 경계가 같아도 포함으로 본다. */
    boolean contains(TimeRange other) {
        return !other.start.isBefore(start) && !other.end.isAfter(end);
    }

    /** 결정 004(D3): 이동 여유 시간을 앞뒤로 붙인 구간. */
    TimeRange widen(Duration before, Duration after) {
        if (before.isNegative() || after.isNegative()) throw new IllegalArgumentException("buffer must not be negative");
        return new TimeRange(start.minus(before), end.plus(after));
    }

    TimeRange widen(Duration bothSides) {
        return widen(bothSides, bothSides);
    }
}
