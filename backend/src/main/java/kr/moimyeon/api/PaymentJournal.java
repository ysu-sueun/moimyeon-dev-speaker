package kr.moimyeon.api;

import java.time.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Called inside the enrollment transaction. Requests a refund; never calls HTTP. */
@Component
class PaymentJournal {
    private final JdbcClient jdbc;
    private final Clock clock;
    PaymentJournal(JdbcClient jdbc, Clock clock) { this.jdbc=jdbc;this.clock=clock; }
    LocalDateTime now(){return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul")));}
    void refund(long application) {
        int changed=jdbc.sql("""
            UPDATE gateway_checkouts SET state='REFUND_PENDING',attempts=0,next_attempt_at=:now,updated_at=:now
            WHERE application_id=:app AND active_key=1 AND state IN ('PAID','APPLIED')
            """).param("app",application).param("now",now()).update();
        boolean pending=changed>0 || jdbc.sql("SELECT EXISTS(SELECT 1 FROM gateway_checkouts WHERE application_id=:app AND active_key=1 AND state IN ('REFUND_PENDING','REFUND_REVIEW'))")
            .param("app",application).query(Boolean.class).single();
        jdbc.sql("UPDATE ranked_payments SET state=:state WHERE application_id=:app AND state IN ('HELD','ALLOCATED','REFUNDED','REFUND_PENDING')")
            .param("state",pending?"REFUND_PENDING":"REFUNDED").param("app",application).update();
    }
}
