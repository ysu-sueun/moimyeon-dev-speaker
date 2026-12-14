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
 * It only calls the same scheduler and payment worker entry points that already run on a timer.
 */
@RestController
@RequestMapping("/api/dev-e2e")
@Profile("visual-e2e")
@ConditionalOnProperty(name = "moimyeon.e2e.control-enabled", havingValue = "true")
class VisualE2eController {
    private final VisualE2eConfig.MutableClock clock;
    private final RankedScheduler scheduler;
    private final PaymentFlow payments;
    private final JdbcClient jdbc;
    private final DataSource dataSource;
    private final String allowedSchema;

    VisualE2eController(VisualE2eConfig.MutableClock clock, RankedScheduler scheduler, PaymentFlow payments,
            JdbcClient jdbc, DataSource dataSource,
            @Value("${moimyeon.e2e.reset-schema:moimyeon_e2e}") String allowedSchema) {
        this.clock = clock;
        this.scheduler = scheduler;
        this.payments = payments;
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.allowedSchema = allowedSchema;
    }

    record ClockView(LocalDateTime now, boolean frozen, String zone) {}
    record SetClock(LocalDateTime at, Boolean frozen) {}
    record Advance(Long seconds, Long minutes, Long hours) {}
    record Pump(Integer rounds, Long advanceSeconds) {}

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

    @PostMapping("/clock/reset")
    ClockView reset() {
        clock.reset();
        return view();
    }

    /** Runs the same sweep the 15-second scheduler runs: decisions, offer expiry, refill, payment deadlines. */
    @PostMapping("/scheduler/sweep")
    ClockView sweep() {
        scheduler.sweep();
        return view();
    }

    /** Runs the payment/refund worker {@code rounds} times (one queued request per round, as the timer does). */
    @PostMapping("/pg/pump")
    Map<String, Object> pump(@RequestBody(required = false) Pump input) {
        int rounds = input == null || input.rounds() == null ? 1 : input.rounds();
        long step = input == null ? 0 : nz(input.advanceSeconds());
        if (rounds < 1 || rounds > 1000 || step < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "rounds 1..1000, advanceSeconds >= 0");
        int processed = 0;
        for (int i = 0; i < rounds; i++) {
            if (payments.tick()) processed++;
            if (step > 0) clock.advance(Duration.ofSeconds(step));
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("rounds", rounds);
        result.put("processed", processed);
        result.put("clock", view());
        return result;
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
