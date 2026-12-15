package kr.moimyeon.api;

import java.time.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import kr.moimyeon.api.BookingTypes.*;
import static kr.moimyeon.api.InstructorProfiles.bad;

/**
 * 강사 수락·거절 (요구서 6-3, 6-4, 결정 006·007·010·015).
 * 수락은 한 트랜잭션에서: 강사 행 잠금 → 요청 행 잠금(id 오름차순) → 기한·상태 확인 → 그 시간이 아직 가능한지 재검사
 * → 확정 일정 생성 + 요청 ACCEPTED + 희망 일정 SELECTED/RELEASED → 겹치는 다른 대기 요청의 희망 일정 자동 마감 → 이력.
 * 이중 확정 방어는 세 겹: 강사 행 잠금(주), 조건부 UPDATE, bookings 같은 시작 시각 유니크 키(예비).
 */
@Service
class BookingResponses {
    static final String REASON_OTHER_SLOT_SELECTED = "OTHER_SLOT_SELECTED";
    static final String REASON_REQUEST_DECLINED = "REQUEST_DECLINED";
    /** 자동 마감 사유: 어느 요청의 확정 때문인지(결정 007). */
    static String closedBy(long requestId) { return "CONFIRMED_REQUEST:" + requestId; }

    private final JdbcClient jdbc;
    private final BookingPolicy policy;
    private final InstructorSchedules schedules;
    private final BookingRequests requests;
    private final TransactionTemplate tx;

    BookingResponses(JdbcClient jdbc, BookingPolicy policy, InstructorSchedules schedules, BookingRequests requests,
                     PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.schedules = schedules;
        this.requests = requests;
        this.tx = InstructorLock.readCommitted(transactions);
    }

    record AcceptInput(Long slotId) {}
    record DeclineInput(String reason, String note) {}
    /** 수락 409 의 conflicts 항목. 강사 본인이므로 네 가지 사유를 그대로 보여 준다. */
    record SlotUnavailable(long slotId, int rank, LocalDateTime startsAt, LocalDateTime endsAt, String code, String reason) {}

    private record Slot(long id, long request, int rank, LocalDateTime start, LocalDateTime end, String status) {
        TimeRange range() { return new TimeRange(start, end); }
    }

    // ---------- 수락 ----------

    BookingRequests.Detail accept(long instructorId, long requestId, AcceptInput in) {
        if (in == null || in.slotId() == null) throw bad("수락할 희망 일정을 고르세요.");
        requests.owned(requestId, "instructor_id", instructorId);
        String expired = tx.execute(status -> {
            InstructorLock.lock(jdbc, instructorId);
            LocalDateTime now = requests.now();
            Slot chosen = slot(in.slotId()).filter(s -> s.request() == requestId)
                    .orElseThrow(() -> bad("이 요청의 희망 일정이 아닙니다."));
            // 자동 마감 후보: 같은 강사의 다른 대기 요청 중, 확정할 시간(± 이동 여유)과 겹치는 희망 일정이 있는 것
            TimeRange wide = chosen.range().widen(policy.travelBuffer(), policy.travelBuffer());
            List<Long> others = jdbc.sql("""
                    SELECT DISTINCT s.request_id FROM booking_request_slots s JOIN booking_requests r ON r.id = s.request_id
                    WHERE s.instructor_id = :i AND s.status = 'OPEN' AND r.status = 'PENDING' AND s.request_id <> :r
                      AND s.starts_at < :hi AND s.ends_at > :lo ORDER BY s.request_id""")
                    .param("i", instructorId).param("r", requestId).param("lo", wide.start()).param("hi", wide.end())
                    .query(Long.class).list();
            // 잠금 순서: 강사 → 요청 행 id 오름차순 (결정 006)
            var lockIds = new TreeSet<Long>(others);
            lockIds.add(requestId);
            jdbc.sql("SELECT id FROM booking_requests WHERE id IN (:ids) ORDER BY id FOR UPDATE").param("ids", lockIds).query(Long.class).list();

            RequestStatus current = RequestStatus.valueOf(jdbc.sql("SELECT status FROM booking_requests WHERE id = :id").param("id", requestId)
                    .query(String.class).single());
            if (current != RequestStatus.PENDING)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 '" + BookingRequests.LABELS.get(current) + "' 상태인 요청입니다.");
            if (requests.expireIfOverdue(requestId, now)) return "응답 기한이 지나 만료된 요청입니다.";
            chosen = slot(chosen.id()).orElseThrow();
            if (!"OPEN".equals(chosen.status()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이 희망 일정은 다른 강의 확정으로 마감되었습니다. 다른 희망 일정을 고르세요.");
            InstructorSchedule schedule = schedules.load(instructorId, chosen.start().toLocalDate(), chosen.end().toLocalDate());
            var reason = schedule.checkIgnoringLeadTime(chosen.range());
            if (reason.isPresent()) {
                var r = reason.get();
                throw new ApiErrors.Conflict("이 시간은 지금 수락할 수 없습니다: " + r.label + ". 거절하거나 다른 희망 일정을 고르세요.",
                        List.of(new SlotUnavailable(chosen.id(), chosen.rank(), chosen.start(), chosen.end(), r.name(), r.label)));
            }

            long client = jdbc.sql("SELECT client_id FROM booking_requests WHERE id = :id").param("id", requestId).query(Long.class).single();
            var keys = new GeneratedKeyHolder();
            try {
                jdbc.sql("""
                        INSERT INTO bookings(request_id,slot_id,instructor_id,client_id,starts_at,ends_at,status,confirmed_at,created_at,updated_at)
                        VALUES(:r,:s,:i,:c,:a,:b,'CONFIRMED',:now,:now,:now)""")
                        .param("r", requestId).param("s", chosen.id()).param("i", instructorId).param("c", client)
                        .param("a", chosen.start()).param("b", chosen.end()).param("now", now).update(keys, "id");
            } catch (DuplicateKeyException sameStart) {
                // 강사 행 잠금 아래라 오지 않아야 한다. 오면 예비 방어(uk_same_start 또는 요청·희망 일정당 1건)가 막은 것.
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 같은 시각에 확정된 강의가 있습니다.");
            }
            long booking = keys.getKey().longValue();
            BookingHistory.write(jdbc, EntityType.BOOKING, booking, null, BookingStatus.CONFIRMED, null, ActorType.INSTRUCTOR, instructorId, now);
            requests.moveRequest(requestId, RequestStatus.PENDING, RequestStatus.ACCEPTED, null, ActorType.INSTRUCTOR, instructorId, now, true);
            moveSlot(chosen.id(), SlotStatus.SELECTED, null, ActorType.INSTRUCTOR, instructorId, now);
            requests.releaseOpenSlots(requestId, REASON_OTHER_SLOT_SELECTED, ActorType.INSTRUCTOR, instructorId, now);

            for (long other : others) {
                if (requests.expireIfOverdue(other, now)) continue;            // 기한이 지난 요청은 마감이 아니라 만료
                var hit = jdbc.sql("""
                        SELECT id FROM booking_request_slots WHERE request_id = :r AND status = 'OPEN' AND starts_at < :hi AND ends_at > :lo ORDER BY id""")
                        .param("r", other).param("lo", wide.start()).param("hi", wide.end()).query(Long.class).list();
                for (long slot : hit) moveSlot(slot, SlotStatus.CLOSED_BY_CONFLICT, closedBy(requestId), ActorType.SYSTEM, null, now);
                long open = jdbc.sql("SELECT COUNT(*) FROM booking_request_slots WHERE request_id = :r AND status = 'OPEN'").param("r", other)
                        .query(Long.class).single();
                if (open == 0)
                    requests.moveRequest(other, RequestStatus.PENDING, RequestStatus.CLOSED_BY_CONFLICT, closedBy(requestId), ActorType.SYSTEM, null, now, false);
            }
            return null;
        });
        if (expired != null) throw new ResponseStatusException(HttpStatus.CONFLICT, expired);
        return requests.instructorDetail(instructorId, requestId);
    }

    // ---------- 거절 ----------

    BookingRequests.Detail decline(long instructorId, long requestId, DeclineInput in) {
        if (in == null || in.reason() == null || in.reason().isBlank()) throw bad("거절 사유를 고르세요.");
        DeclineReason reason;
        try { reason = DeclineReason.valueOf(in.reason().strip()); }
        catch (IllegalArgumentException e) { throw bad("거절 사유는 SCHEDULE, TOPIC_MISMATCH, TERMS_MISMATCH, OTHER 중 하나입니다."); }
        String note = in.note() == null || in.note().isBlank() ? null : in.note().strip();
        if (note != null && note.length() > 300) throw bad("거절 메모는 300자까지 입력할 수 있습니다.");
        requests.owned(requestId, "instructor_id", instructorId);
        String expired = tx.execute(status -> {
            InstructorLock.lock(jdbc, instructorId);
            RequestStatus current = requests.lockRequest(requestId);
            LocalDateTime now = requests.now();
            if (current != RequestStatus.PENDING)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 '" + BookingRequests.LABELS.get(current) + "' 상태인 요청입니다.");
            if (requests.expireIfOverdue(requestId, now)) return "응답 기한이 지나 만료된 요청입니다.";
            BookingTypes.requireRequestTransition(RequestStatus.PENDING, RequestStatus.DECLINED);
            int changed = jdbc.sql("""
                    UPDATE booking_requests SET status = 'DECLINED', decline_reason = :reason, decline_note = :note, responded_at = :now, updated_at = :now
                    WHERE id = :id AND status = 'PENDING'""")
                    .param("reason", reason.name()).param("note", note).param("now", now).param("id", requestId).update();
            if (changed != 1) throw new IllegalStateException("request " + requestId + " was not PENDING");
            BookingHistory.write(jdbc, EntityType.REQUEST, requestId, RequestStatus.PENDING, RequestStatus.DECLINED, reason.name(),
                    ActorType.INSTRUCTOR, instructorId, now);
            requests.releaseOpenSlots(requestId, REASON_REQUEST_DECLINED, ActorType.INSTRUCTOR, instructorId, now);
            return null;
        });
        if (expired != null) throw new ResponseStatusException(HttpStatus.CONFLICT, expired);
        return requests.instructorDetail(instructorId, requestId);
    }

    // ---------- 도우미 ----------

    private Optional<Slot> slot(long id) {
        return jdbc.sql("SELECT id, request_id, preference_rank, starts_at, ends_at, status FROM booking_request_slots WHERE id = :id")
                .param("id", id).query((rs, n) -> new Slot(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getObject(4, LocalDateTime.class),
                        rs.getObject(5, LocalDateTime.class), rs.getString(6))).optional();
    }

    private void moveSlot(long id, SlotStatus to, String reason, ActorType actor, Long actorId, LocalDateTime now) {
        BookingTypes.requireSlotTransition(SlotStatus.OPEN, to);
        int changed = jdbc.sql("UPDATE booking_request_slots SET status = :to, updated_at = :now WHERE id = :id AND status = 'OPEN'")
                .param("to", to.name()).param("now", now).param("id", id).update();
        if (changed != 1) throw new IllegalStateException("slot " + id + " was not OPEN");
        BookingHistory.write(jdbc, EntityType.SLOT, id, SlotStatus.OPEN, to, reason, actor, actorId, now);
    }
}
