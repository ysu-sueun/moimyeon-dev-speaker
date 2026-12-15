package kr.moimyeon.api;

import java.util.Objects;

/** 섭외 도메인의 상태와 코드 값. 이름과 전이 규칙은 결정 010(D10), DB CHECK 제약은 db/07 과 같다. */
final class BookingTypes {
    private BookingTypes() {}

    /** 섭외 요청. PENDING 에서만 다른 상태로 갈 수 있고, 나머지는 끝 상태다. */
    enum RequestStatus {
        PENDING, ACCEPTED, DECLINED, EXPIRED, CLOSED_BY_CONFLICT, CANCELLED_BY_CLIENT;

        boolean canMoveTo(RequestStatus next) { return this == PENDING && next != PENDING; }
        boolean terminal() { return this != PENDING; }
    }

    /** 희망 일정. OPEN 에서만 다른 상태로 갈 수 있다(결정 007 D11). */
    enum SlotStatus {
        OPEN, SELECTED, RELEASED, CLOSED_BY_CONFLICT;

        boolean canMoveTo(SlotStatus next) { return this == OPEN && next != OPEN; }
        boolean terminal() { return this != OPEN; }
    }

    /** 확정 일정(강사 캘린더). CANCELLED 는 P1 확정 후 취소에서만 쓴다. */
    enum BookingStatus {
        CONFIRMED, COMPLETED, CANCELLED;

        boolean canMoveTo(BookingStatus next) { return this == CONFIRMED && next != CONFIRMED; }
        boolean terminal() { return this != CONFIRMED; }
    }

    /** 강사 거절 사유(요구서 6-4). */
    enum DeclineReason { SCHEDULE, TOPIC_MISMATCH, TERMS_MISMATCH, OTHER }

    /** 외부 일정 종류. 이동 여유 시간은 강의에만 붙인다(결정 004 D3). */
    enum BlockKind {
        EXTERNAL_LECTURE(true), PERSONAL(false);

        final boolean travelBuffered;
        BlockKind(boolean travelBuffered) { this.travelBuffered = travelBuffered; }
    }

    enum FeeType { HOURLY, PER_LECTURE, NEGOTIABLE }

    enum ActorType { CLIENT, INSTRUCTOR, SYSTEM }

    enum EntityType { REQUEST, SLOT, BOOKING }

    /** 허용되지 않은 전이는 코드 실수이므로 바로 실패시킨다. */
    static void requireRequestTransition(RequestStatus from, RequestStatus to) {
        if (!Objects.requireNonNull(from).canMoveTo(Objects.requireNonNull(to)))
            throw new IllegalStateException("request " + from + " -> " + to + " is not allowed");
    }

    static void requireSlotTransition(SlotStatus from, SlotStatus to) {
        if (!Objects.requireNonNull(from).canMoveTo(Objects.requireNonNull(to)))
            throw new IllegalStateException("slot " + from + " -> " + to + " is not allowed");
    }

    static void requireBookingTransition(BookingStatus from, BookingStatus to) {
        if (!Objects.requireNonNull(from).canMoveTo(Objects.requireNonNull(to)))
            throw new IllegalStateException("booking " + from + " -> " + to + " is not allowed");
    }
}
