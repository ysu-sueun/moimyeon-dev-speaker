package kr.moimyeon.api;

import java.security.Principal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static kr.moimyeon.api.AccountController.userId;

@RestController
@RequestMapping("/api")
class CourseController {
    private final JdbcClient jdbc;
    private final CourseRegistration registration;

    CourseController(JdbcClient jdbc, CourseRegistration registration) {
        this.jdbc = jdbc;
        this.registration = registration;
    }

    @GetMapping("/courses")
    List<CourseSummary> courses(@RequestParam(defaultValue = "9223372036854775807") long before) {
        return jdbc.sql("""
                SELECT id, title, region, price, status FROM courses
                WHERE id < :before ORDER BY id DESC LIMIT 20
                """).param("before", before).query(CourseController::summary).list();
    }

    @GetMapping("/courses/{id}")
    CourseDetail detail(@PathVariable long id, Principal principal) {
        Long viewer = principal == null ? null : userId(principal);
        CourseDetail course = jdbc.sql("""
                SELECT c.id, c.title, c.region, c.price, c.status, c.description,
                       c.min_capacity, c.max_capacity, c.category, (SELECT name FROM users host WHERE host.id=c.host_id) AS host_name, e.status AS my_enrollment,
                       EXISTS (SELECT 1 FROM ranked_recruitments r WHERE r.course_id=c.id) AS ranked,
                       CASE WHEN u.role = 'HOST' AND c.host_id = u.id THEN TRUE ELSE FALSE END AS owned,
                       CASE WHEN (u.role = 'HOST' AND c.host_id = u.id)
                             OR (c.status = 'CONFIRMED' AND e.status = 'CONFIRMED'
                                 AND e.confirmed_slot_id = c.confirmed_slot_id
                                 AND EXISTS (SELECT 1 FROM payments p WHERE p.enrollment_id = e.id
                                     AND p.user_id = u.id AND p.status = 'PAID'))
                             OR (c.status='CONFIRMED' AND EXISTS (
                                 SELECT 1 FROM ranked_applications ra
                                 JOIN ranked_payments rp ON rp.application_id=ra.id
                                 WHERE ra.course_id=c.id AND ra.user_id=u.id
                                   AND ra.state='REGISTERED' AND rp.state IN ('PAID','ALLOCATED') AND EXISTS (SELECT 1 FROM course_slots cs WHERE cs.id=ra.assigned_slot_id AND cs.status='CONFIRMED')))
                            THEN c.address_detail END AS visible_address
                FROM courses c
                LEFT JOIN users u ON u.id = :viewer
                LEFT JOIN enrollments e ON e.course_id = c.id AND e.user_id = u.id
                WHERE c.id = :id
                """).param("viewer", viewer, java.sql.Types.BIGINT).param("id", id)
                .query((rs, row) -> new CourseDetail(summary(rs, row), rs.getString("description"),
                        rs.getInt("min_capacity"), rs.getInt("max_capacity"), rs.getBoolean("ranked"), rs.getBoolean("owned"),
                        rs.getString("my_enrollment"), rs.getString("visible_address"), List.of(), rs.getString("category"), rs.getString("host_name")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return new CourseDetail(course.course(), course.description(), course.minCapacity(),
                course.maxCapacity(), course.ranked(), course.owned(), course.myEnrollment(), course.addressDetail(), slots(id), course.category(), course.hostName());
    }

    @GetMapping("/host/courses")
    List<HostCourseSummary> hostCourses(Principal principal,
            @RequestParam(defaultValue = "9223372036854775807") long before,
            @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status) {
        long host = requireHost(principal);
        return jdbc.sql("""
                SELECT c.id, c.title, c.region, c.price, c.status, c.category,
                       COALESCE(r.closes_at,(SELECT MIN(s.decision_at) FROM course_slots s
                              WHERE s.course_id=c.id AND s.status='OPEN')) AS closes_at,
                       (SELECT MIN(s.starts_at) FROM course_slots s WHERE s.course_id=c.id AND s.status='CONFIRMED') AS starts_at,
                       (SELECT COUNT(*) FROM ranked_applications a WHERE a.course_id=c.id
                          AND (CASE WHEN c.status='CONFIRMED' THEN a.state='REGISTERED'
                                    ELSE a.state NOT IN ('CANCELLED','PAYMENT_FAILED') END)) +
                       (SELECT COUNT(*) FROM enrollments e WHERE e.course_id=c.id
                          AND (CASE WHEN c.status='CONFIRMED' THEN e.status='CONFIRMED'
                                    ELSE e.status NOT IN ('CANCELLED','PAYMENT_FAILED','RELEASED') END)) AS participants
                FROM (SELECT id,title,region,price,status,category FROM courses
                      WHERE host_id=:host AND id<:before
                        AND (:q='' OR LOCATE(LOWER(:q),LOWER(title))>0)
                        AND (:status='' OR status=:status)
                      ORDER BY id DESC LIMIT 20) c
                LEFT JOIN ranked_recruitments r ON r.course_id=c.id ORDER BY c.id DESC
                """).param("host", host).param("before", before).param("q", q.strip()).param("status", status)
                .query((rs,row) -> new HostCourseSummary(rs.getLong("id"), rs.getString("title"),
                        rs.getString("region"), rs.getInt("price"), rs.getString("status"), rs.getString("category"),
                        rs.getObject("closes_at", LocalDateTime.class), rs.getObject("starts_at", LocalDateTime.class),
                        rs.getLong("participants"))).list();
    }

    @GetMapping("/host/course-counts")
    List<CourseCount> hostCourseCounts(Principal principal) {
        return jdbc.sql("SELECT status, COUNT(*) AS n FROM courses WHERE host_id=:host GROUP BY status")
                .param("host", requireHost(principal))
                .query((rs,row) -> new CourseCount(rs.getString("status"), rs.getLong("n"))).list();
    }

    @GetMapping("/host/courses/{id}")
    CourseDetail hostCourse(@PathVariable long id, Principal principal) {
        requireHost(principal);
        CourseDetail course = detail(id, principal);
        if (!course.owned()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return course;
    }

    @PostMapping("/host/courses")
    @ResponseStatus(HttpStatus.CREATED)
    CreatedCourse create(@RequestBody CreateCourse input, Principal principal) {
        return new CreatedCourse(registration.create(requireHost(principal), input));
    }

    private long requireHost(Principal principal) {
        long id = userId(principal);
        boolean host = jdbc.sql("SELECT EXISTS (SELECT 1 FROM users WHERE id = :id AND role = 'HOST')")
                .param("id", id).query(Boolean.class).single();
        if (!host) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return id;
    }

    private List<Slot> slots(long id) {
        return jdbc.sql("""
                SELECT id, starts_at, ends_at, decision_at, status, active_count
                FROM course_slots WHERE course_id = :id ORDER BY starts_at, id
                """).param("id", id).query((rs, row) -> new Slot(rs.getLong("id"),
                        rs.getObject("starts_at", LocalDateTime.class),
                        rs.getObject("ends_at", LocalDateTime.class),
                        rs.getObject("decision_at", LocalDateTime.class),
                        rs.getString("status"), rs.getInt("active_count"))).list();
    }

    private static CourseSummary summary(ResultSet rs, int row) throws SQLException {
        return new CourseSummary(rs.getLong("id"), rs.getString("title"), rs.getString("region"),
                rs.getInt("price"), rs.getString("status"));
    }

    record CourseSummary(long id, String title, String region, int price, String status) {}
    record HostCourseSummary(long id, String title, String region, int price, String status, String category,
                             LocalDateTime closesAt, LocalDateTime startsAt, long participants) {}
    record CourseCount(String status, long count) {}
    record CourseDetail(CourseSummary course, String description, int minCapacity, int maxCapacity,
                        boolean ranked, boolean owned, String myEnrollment, String addressDetail, List<Slot> slots, String category, String hostName) {}
    record Slot(long id, LocalDateTime startsAt, LocalDateTime endsAt,
                LocalDateTime decisionAt, String status, int activeCount) {}
    record CreateCourse(String title, String description, String category, String region,
                        String address, Integer price, Integer minCapacity, Integer maxCapacity,
                        List<NewSlot> slots) {}
    record NewSlot(LocalDateTime startsAt, LocalDateTime endsAt, LocalDateTime decisionAt) {}
    record CreatedCourse(long id) {}
}
