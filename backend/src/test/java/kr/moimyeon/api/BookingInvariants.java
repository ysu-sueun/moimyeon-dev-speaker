package kr.moimyeon.api;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import kr.moimyeon.api.BookingTypes.*;
import static org.junit.jupiter.api.Assertions.*;

/** 테스트 공용 불변식 검사 (요구서 7장 "상태가 바뀔 때마다 이력 행이 정확히 1개씩", "이중 확정 0건"). */
final class BookingInvariants {
    private BookingInvariants() {}

    /**
     * 요청·희망 일정·확정 일정마다 이력이 "없음 → … → 지금 상태"로 빈틈·중복 없이 이어지고, 각 단계가 허용된 전이인지 본다.
     * 이력 행이 빠지면 사슬이 끊기고, 같은 전이가 두 번 쓰이면 두 번째 행의 이전 상태가 앞 행의 다음 상태와 달라 드러난다.
     * @return 검사한 이력 행 수
     */
    static int assertHistoryMatchesState(JdbcClient jdbc) {
        record Row(String type, long id, String from, String to) {}
        var rows = jdbc.sql("SELECT entity_type, entity_id, from_status, to_status FROM booking_status_history ORDER BY id")
                .query((rs, n) -> new Row(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4))).list();
        var chains = new LinkedHashMap<String, List<Row>>();
        for (Row r : rows) chains.computeIfAbsent(r.type() + "#" + r.id(), k -> new ArrayList<>()).add(r);
        var current = new LinkedHashMap<String, String>();
        jdbc.sql("SELECT id, status FROM booking_requests").query((rs, n) -> current.put("REQUEST#" + rs.getLong(1), rs.getString(2))).list();
        jdbc.sql("SELECT id, status FROM booking_request_slots").query((rs, n) -> current.put("SLOT#" + rs.getLong(1), rs.getString(2))).list();
        jdbc.sql("SELECT id, status FROM bookings").query((rs, n) -> current.put("BOOKING#" + rs.getLong(1), rs.getString(2))).list();
        assertEquals(current.keySet(), chains.keySet(), "이력이 없는 엔티티나 엔티티 없는 이력");
        for (var e : chains.entrySet()) {
            String prev = null;
            for (Row r : e.getValue()) {
                assertEquals(prev, r.from(), e.getKey() + " 이력 사슬이 끊김/중복: " + e.getValue());
                if (prev != null) assertTrue(allowed(r.type(), prev, r.to()), e.getKey() + " 허용되지 않은 전이 " + prev + "→" + r.to());
                prev = r.to();
            }
            assertEquals(current.get(e.getKey()), prev, e.getKey() + " 마지막 이력 ≠ 지금 상태");
        }
        return rows.size();
    }

    private static boolean allowed(String type, String from, String to) {
        return switch (type) {
            case "REQUEST" -> RequestStatus.valueOf(from).canMoveTo(RequestStatus.valueOf(to));
            case "SLOT" -> SlotStatus.valueOf(from).canMoveTo(SlotStatus.valueOf(to));
            case "BOOKING" -> BookingStatus.valueOf(from).canMoveTo(BookingStatus.valueOf(to));
            default -> false;
        };
    }

    record Overlaps(int raw, int buffer) {}

    /** 같은 강사의 유효 확정(취소 제외) 쌍 중 시간이 겹치는 쌍(raw)과 이동 여유까지 겹치는 쌍(buffer, raw 포함). */
    static Overlaps doubleBookings(JdbcClient jdbc, Duration buffer) {
        record B(long instructor, LocalDateTime s, LocalDateTime e) {}
        var list = jdbc.sql("SELECT instructor_id, starts_at, ends_at FROM bookings WHERE status <> 'CANCELLED' ORDER BY instructor_id, starts_at")
                .query((rs, n) -> new B(rs.getLong(1), rs.getObject(2, LocalDateTime.class), rs.getObject(3, LocalDateTime.class))).list();
        int raw = 0, wide = 0;
        for (int i = 0; i < list.size(); i++)
            for (int j = i + 1; j < list.size() && list.get(j).instructor() == list.get(i).instructor(); j++) {
                B a = list.get(i), b = list.get(j);
                if (a.s().isBefore(b.e()) && b.s().isBefore(a.e())) raw++;
                if (a.s().isBefore(b.e().plus(buffer)) && b.s().isBefore(a.e().plus(buffer))) wide++;
            }
        return new Overlaps(raw, wide);
    }
}
