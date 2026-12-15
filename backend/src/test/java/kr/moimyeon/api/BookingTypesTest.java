package kr.moimyeon.api;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import kr.moimyeon.api.BookingTypes.*;
import static org.junit.jupiter.api.Assertions.*;

/** 결정 010 전이표를 그대로 검사한다. 허용 전이 외에는 모두 거부되어야 한다. */
class BookingTypesTest {
    @Test void requestMovesOnlyFromPendingToEveryOtherState() {
        for (RequestStatus from : RequestStatus.values()) for (RequestStatus to : RequestStatus.values()) {
            boolean allowed = from == RequestStatus.PENDING && to != RequestStatus.PENDING;
            assertEquals(allowed, from.canMoveTo(to), from + " -> " + to);
            if (allowed) assertDoesNotThrow(() -> BookingTypes.requireRequestTransition(from, to));
            else assertThrows(IllegalStateException.class, () -> BookingTypes.requireRequestTransition(from, to));
        }
        assertEquals(EnumSet.of(RequestStatus.ACCEPTED, RequestStatus.DECLINED, RequestStatus.EXPIRED,
                RequestStatus.CLOSED_BY_CONFLICT, RequestStatus.CANCELLED_BY_CLIENT),
                EnumSet.complementOf(EnumSet.of(RequestStatus.PENDING)));
    }

    @Test void slotMovesOnlyFromOpen() {
        for (SlotStatus from : SlotStatus.values()) for (SlotStatus to : SlotStatus.values()) {
            boolean allowed = from == SlotStatus.OPEN && to != SlotStatus.OPEN;
            assertEquals(allowed, from.canMoveTo(to), from + " -> " + to);
            if (!allowed) assertThrows(IllegalStateException.class, () -> BookingTypes.requireSlotTransition(from, to));
        }
    }

    @Test void bookingMovesOnlyFromConfirmed() {
        for (BookingStatus from : BookingStatus.values()) for (BookingStatus to : BookingStatus.values()) {
            boolean allowed = from == BookingStatus.CONFIRMED && to != BookingStatus.CONFIRMED;
            assertEquals(allowed, from.canMoveTo(to), from + " -> " + to);
            if (!allowed) assertThrows(IllegalStateException.class, () -> BookingTypes.requireBookingTransition(from, to));
        }
    }

    @Test void terminalStatesAreExactlyTheNonInitialOnes() {
        assertFalse(RequestStatus.PENDING.terminal());
        assertFalse(SlotStatus.OPEN.terminal());
        assertFalse(BookingStatus.CONFIRMED.terminal());
        assertTrue(RequestStatus.EXPIRED.terminal());
        assertTrue(SlotStatus.RELEASED.terminal());
        assertTrue(BookingStatus.COMPLETED.terminal());
    }

    @Test void travelBufferAppliesToExternalLecturesOnly() {
        assertTrue(BlockKind.EXTERNAL_LECTURE.travelBuffered);
        assertFalse(BlockKind.PERSONAL.travelBuffered);
    }
}
