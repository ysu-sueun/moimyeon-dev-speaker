package kr.moimyeon.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class RankedScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(RankedScheduler.class);
    private final JdbcClient jdbc;
    private final RankedRecruitment service;
    private final ConsentRecruitment consent;

    RankedScheduler(JdbcClient jdbc, RankedRecruitment service, ConsentRecruitment consent) {
        this.jdbc = jdbc;
        this.service = service;
        this.consent = consent;
    }

    @Scheduled(fixedDelayString = "${moimyeon.ranked.sweep-ms:15000}", initialDelay = 15000)
    void sweep() {
        var now = consent.now();
        var due = jdbc.sql("""
                SELECT course_id FROM ranked_recruitments WHERE decided_at IS NULL AND closes_at<=:now
                ORDER BY closes_at,course_id LIMIT 20
                """).param("now", now).query(Long.class).list();
        for (long id : due) {
            try { if (consent.supports(id)) consent.decide(id, null); else service.decide(id, null); }
            catch (RuntimeException failure) { LOG.error("Ranked decision failed for course {}", id, failure); }
        }
        var earliestStart = now.toLocalDate().plusDays(now.toLocalTime().isAfter(java.time.LocalTime.of(18,0)) ? 2 : 1).atStartOfDay();
        var ongoing = jdbc.sql("""
                SELECT r.course_id FROM ranked_recruitments r
                WHERE r.flow_version=2 AND r.phase IN ('PROPOSING','CONFIRMED')
                AND EXISTS (SELECT 1 FROM course_slots s JOIN ranked_sessions ss ON ss.slot_id=s.id
                    WHERE s.course_id=r.course_id AND s.status IN ('CONFIRMED','AWAITING_HOST')
                    AND ss.session_no=1 AND ss.starts_at>=:earliestStart)
                UNION
                SELECT r.course_id FROM ranked_recruitments r
                WHERE r.flow_version=2 AND r.phase='PROPOSING'
                UNION
                SELECT DISTINCT a.course_id FROM ranked_applications a
                JOIN ranked_recruitments r ON r.course_id=a.course_id
                JOIN ranked_payments p ON p.application_id=a.id
                WHERE r.flow_version=2 AND p.state='HELD'
                """).param("earliestStart", earliestStart).query(Long.class).list();
        for (long id : ongoing) {
            try { consent.sweep(id); }
            catch (RuntimeException failure) { LOG.error("Consent refill failed for course {}", id, failure); }
        }
        var expired = jdbc.sql("""
                SELECT DISTINCT a.course_id FROM ranked_applications a
                JOIN ranked_recruitments r ON r.course_id=a.course_id
                WHERE r.flow_version=1 AND a.state='PAYMENT_PENDING' AND payment_due_at<=:now ORDER BY a.course_id LIMIT 20
                """).param("now", now).query(Long.class).list();
        for (long id : expired) {
            try { service.expire(id); }
            catch (RuntimeException failure) { LOG.error("Payment deadline failed for course {}", id, failure); }
        }
    }
}
