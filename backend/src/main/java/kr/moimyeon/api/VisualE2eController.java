package kr.moimyeon.api;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Visual E2E control API (time injection and immediate worker runs). Exists only with the
 * {@code visual-e2e} profile AND {@code moimyeon.e2e.control-enabled=true}; see {@link VisualE2eConfig}.
 * 3a단계에서 모집 스케줄러와 결제 워커(/pg/pump) 호출을 뺐다(결정 002, 008).
 * 6b단계: /scheduler/sweep 은 섭외 응답 기한 만료·강의 완료 스케줄러(BookingSweeper)를 바로 한 번 돌린다.
 */
@RestController
@RequestMapping("/api/dev-e2e")
@Profile("visual-e2e")
@ConditionalOnProperty(name = "moimyeon.e2e.control-enabled", havingValue = "true")
class VisualE2eController {
    private final VisualE2eConfig.MutableClock clock;
    private final BookingSweeper sweeper;
    private final JdbcClient jdbc;
    private final DataSource dataSource;
    private final String allowedSchema;

    VisualE2eController(VisualE2eConfig.MutableClock clock, BookingSweeper sweeper,
            JdbcClient jdbc, DataSource dataSource,
            @Value("${moimyeon.e2e.reset-schema:moimyeon_e2e}") String allowedSchema) {
        this.clock = clock;
        this.sweeper = sweeper;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.allowedSchema = allowedSchema;
    }

    record ClockView(LocalDateTime now, boolean frozen, String zone) {}
    record SetClock(LocalDateTime at, Boolean frozen) {}
    record Advance(Long seconds, Long minutes, Long hours) {}

    private ClockView view() { return new ClockView(clock.now(), clock.frozen(), "Asia/Seoul"); }

    @GetMapping("/clock")
    ClockView current() { return view(); }

    @GetMapping("/info")
    Map<String, Object> info() {
        var result = new LinkedHashMap<String, Object>();
        result.put("schema", jdbc.sql("SELECT DATABASE()").query(String.class).single());
        result.put("resetSchema", allowedSchema);
        result.put("clock", view());
        return result;
    }

    @PostMapping("/clock/set")
    ClockView set(@RequestBody SetClock input) {
        if (input == null || input.at() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "at is required");
        clock.set(input.at(), input.frozen() == null || input.frozen());
        return view();
    }

    @PostMapping("/clock/advance")
    ClockView advance(@RequestBody Advance input) {
        long seconds = (input == null ? 0 : nz(input.seconds()) + nz(input.minutes()) * 60 + nz(input.hours()) * 3600);
        if (seconds < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "time cannot move backwards with advance");
        clock.advance(Duration.ofSeconds(seconds));
        return view();
    }

    /** 타이머(moimyeon.booking.sweep-interval)가 도는 것과 같은 만료·완료 처리를 지금 시계로 한 번 돌린다. */
    @PostMapping("/scheduler/sweep")
    Map<String, Object> sweep() {
        var r = sweeper.sweep();
        var result = new LinkedHashMap<String, Object>();
        result.put("expired", r.expired());
        result.put("completed", r.completed());
        result.put("failed", r.failed());
        result.put("clock", view());
        return result;
    }

    @PostMapping("/clock/reset")
    ClockView reset() {
        clock.reset();
        return view();
    }

    /** Deletes rows only when connected to the dedicated E2E schema. Table structure is kept. */
    @PostMapping("/reset")
    Map<String, Object> resetData() throws SQLException {
        List<String> cleared = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            String schema = connection.getCatalog();
            if (schema == null || !schema.equals(allowedSchema) || !schema.endsWith("_e2e")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "reset refused: connected schema '" + schema + "' is not the dedicated E2E schema");
            }
            List<String> tables = new ArrayList<>();
            try (var rows = statement.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'")) {
                while (rows.next()) tables.add(rows.getString(1));
            }
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (String table : tables) {
                    statement.execute("TRUNCATE TABLE `" + table.replace("`", "``") + "`");
                    cleared.add(table);
                }
            } finally {
                statement.execute("SET FOREIGN_KEY_CHECKS=1");
            }
        }
        clock.reset();
        var result = new LinkedHashMap<String, Object>();
        result.put("cleared", cleared);
        result.put("clock", view());
        return result;
    }

    private static long nz(Long value) { return value == null ? 0 : value; }
}
