package kr.moimyeon.api;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import kr.moimyeon.api.BookingTypes.ActorType;
import kr.moimyeon.api.BookingTypes.EntityType;

/** 상태 이력 1행 쓰기(결정 010). 전이와 같은 트랜잭션 안에서만 부른다. 처음 생성은 from = null. */
final class BookingHistory {
    private BookingHistory() {}

    static void write(JdbcClient jdbc, EntityType entity, long entityId, Enum<?> from, Enum<?> to, String reason,
                      ActorType actor, Long actorId, LocalDateTime at) {
        if ((actor == ActorType.SYSTEM) != (actorId == null)) throw new IllegalArgumentException("SYSTEM 만 처리자 id 가 없다");
        jdbc.sql("""
                INSERT INTO booking_status_history(entity_type,entity_id,from_status,to_status,reason,actor_type,actor_id,occurred_at)
                VALUES(:type,:id,:from,:to,:reason,:actor,:actorId,:at)""")
                .param("type", entity.name()).param("id", entityId).param("from", from == null ? null : from.name())
                .param("to", to.name()).param("reason", reason).param("actor", actor.name()).param("actorId", actorId)
                .param("at", at).update();
    }
}
