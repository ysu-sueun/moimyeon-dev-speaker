package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static kr.moimyeon.api.AccountController.required;

@Service
class CourseRegistration {
    private final JdbcClient jdbc;

    private final java.time.Clock clock;

    CourseRegistration(JdbcClient jdbc) {
        this(jdbc, java.time.Clock.system(ZoneId.of("Asia/Seoul")));
    }

    @org.springframework.beans.factory.annotation.Autowired
    CourseRegistration(JdbcClient jdbc, java.time.Clock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
    }

    @Transactional
    public long create(long host, CourseController.CreateCourse input) {
        if (input.price() == null || input.price() < 0
                || input.minCapacity() == null || input.minCapacity() < 1
                || input.maxCapacity() == null || input.maxCapacity() < input.minCapacity()
                || input.slots() == null || input.slots().isEmpty() || input.slots().size() > 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        var starts = new HashSet<LocalDateTime>();
        for (var slot : input.slots()) {
            if (slot == null || slot.startsAt() == null || slot.endsAt() == null
                    || !slot.endsAt().isAfter(slot.startsAt())
                    || !decision(slot).isAfter(now)
                    || decision(slot).isAfter(slot.startsAt().minusHours(24))
                    || !starts.add(slot.startsAt())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        long id = insertCourse(host, input);
        for (var slot : input.slots()) {
            jdbc.sql("""
                    INSERT INTO course_slots(course_id, starts_at, ends_at, decision_at)
                    VALUES (:id, :starts, :ends, :decision)
                    """).param("id", id).param("starts", slot.startsAt()).param("ends", slot.endsAt())
                    .param("decision", decision(slot)).update();
        }
        return id;
    }

    long insertCourse(long host, CourseController.CreateCourse input) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO courses(host_id, title, description, category, region, address_detail,
                    price, min_capacity, max_capacity)
                VALUES (:host, :title, :description, :category, :region, :address, :price, :min, :max)
                """).param("host", host).param("title", required(input.title(), 100))
                .param("description", required(input.description(), 5000))
                .param("category", required(input.category(), 30))
                .param("region", required(input.region(), 50))
                .param("address", required(input.address(), 255))
                .param("price", input.price()).param("min", input.minCapacity())
                .param("max", input.maxCapacity()).update(key);
        return key.getKey().longValue();
    }

    private LocalDateTime decision(CourseController.NewSlot slot) {
        if (slot.decisionAt() != null) return slot.decisionAt();
        return slot.startsAt().toLocalDate().minusDays(2).atTime(18, 0);
    }
}
