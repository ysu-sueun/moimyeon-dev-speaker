package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import kr.moimyeon.api.BookingTypes.*;

/**
 * 응답 기한 만료(결정 005 D6)와 강의 완료(결정 011 D17) 스케줄러.
 * 한 건씩 자기 트랜잭션에서 강사 행 → 요청/확정 행 순서로 잠그고(결정 006), 잠근 뒤 상태·시각을 다시 본다.
 * 그래서 후보를 고른 뒤 수락·취소가 먼저 끝났으면 아무것도 하지 않는다. 한 건이 실패해도 나머지는 계속한다.
 */
@Component
class BookingSweeper {
    static final String REASON_LECTURE_ENDED = "LECTURE_ENDED";
    private static final Logger LOG = LoggerFactory.getLogger(BookingSweeper.class);
    private final JdbcClient jdbc;
    private final BookingPolicy policy;
    private final BookingRequests requests;
    private final TransactionTemplate tx;
    private final int batch;

    BookingSweeper(JdbcClient jdbc, BookingPolicy policy, BookingRequests requests, PlatformTransactionManager transactions,
                   @Value("${moimyeon.booking.sweep-batch}") int batch) {
        if (batch < 1 || batch > 1000) throw new IllegalArgumentException("moimyeon.booking.sweep-batch must be 1..1000");
        this.jdbc = jdbc;
        this.policy = policy;
        this.requests = requests;
        this.tx = InstructorLock.readCommitted(transactions);
        this.batch = batch;
    }

    record Result(int expired, int completed, int failed) {}
    private record Due(long id, long instructor) {}

    @Scheduled(fixedDelayString = "${moimyeon.booking.sweep-interval}", initialDelayString = "${moimyeon.booking.sweep-interval}")
    void onTimer() {
        Result r = sweep();
        if (r.expired() + r.completed() + r.failed() > 0) LOG.info("booking sweep: expired={} completed={} failed={}", r.expired(), r.completed(), r.failed());
    }

    /** 지금 시각 기준으로 처리할 것을 모두 처리한다(한 번에 batch 건씩 고르고, 남은 것이 없을 때까지). */
    Result sweep() {
        LocalDateTime now = requests.now();
        int expired = 0, completed = 0, failed = 0;
        long afterRequest = 0, afterBooking = 0;
        while (true) {
            List<Due> due = jdbc.sql("""
                    SELECT id, instructor_id FROM booking_requests WHERE status = 'PENDING' AND response_due_at <= :now AND id > :after
                    ORDER BY id LIMIT :limit""").param("now", now).param("after", afterRequest).param("limit", batch)
                    .query((rs, n) -> new Due(rs.getLong(1), rs.getLong(2))).list();
            for (Due d : due) {
                try { if (Boolean.TRUE.equals(tx.execute(s -> expire(d, now)))) expired++; }
                catch (RuntimeException e) { failed++; LOG.error("expiry failed for request {}", d.id(), e); }
                afterRequest = d.id();
            }
            if (due.size() < batch) break;
        }
        LocalDateTime endedBefore = now.minus(policy.completionDelay());
        while (true) {
            List<Due> done = jdbc.sql("""
                    SELECT id, instructor_id FROM bookings WHERE status = 'CONFIRMED' AND ends_at <= :ended AND id > :after
                    ORDER BY id LIMIT :limit""").param("ended", endedBefore).param("after", afterBooking).param("limit", batch)
                    .query((rs, n) -> new Due(rs.getLong(1), rs.getLong(2))).list();
            for (Due d : done) {
                try { if (Boolean.TRUE.equals(tx.execute(s -> complete(d, now, endedBefore)))) completed++; }
                catch (RuntimeException e) { failed++; LOG.error("completion failed for booking {}", d.id(), e); }
                afterBooking = d.id();
            }
            if (done.size() < batch) break;
        }
        return new Result(expired, completed, failed);
    }

    private boolean expire(Due d, LocalDateTime now) {
        InstructorLock.lock(jdbc, d.instructor());
        requests.lockRequest(d.id());
        return requests.expireIfOverdue(d.id(), now);           // 잠근 뒤 상태·기한을 다시 본다
    }

    private boolean complete(Due d, LocalDateTime now, LocalDateTime endedBefore) {
        InstructorLock.lock(jdbc, d.instructor());
        var status = jdbc.sql("SELECT status FROM bookings WHERE id = :id AND ends_at <= :ended FOR UPDATE")
                .param("id", d.id()).param("ended", endedBefore).query(String.class).optional();
        if (status.isEmpty() || !"CONFIRMED".equals(status.get())) return false;
        BookingTypes.requireBookingTransition(BookingStatus.CONFIRMED, BookingStatus.COMPLETED);
        int changed = jdbc.sql("UPDATE bookings SET status = 'COMPLETED', completed_at = :now, updated_at = :now WHERE id = :id AND status = 'CONFIRMED'")
                .param("now", now).param("id", d.id()).update();
        if (changed != 1) throw new IllegalStateException("booking " + d.id() + " was not CONFIRMED");
        BookingHistory.write(jdbc, EntityType.BOOKING, d.id(), BookingStatus.CONFIRMED, BookingStatus.COMPLETED, REASON_LECTURE_ENDED,
                ActorType.SYSTEM, null, now);
        return true;
    }
}
