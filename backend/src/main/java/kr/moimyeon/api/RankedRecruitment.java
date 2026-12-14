package kr.moimyeon.api;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static kr.moimyeon.api.AccountController.required;
import static kr.moimyeon.api.RankedAllocator.*;

@Service
class RankedRecruitment {
    private final JdbcClient jdbc;
    private final CourseRegistration courses;

    private final java.time.Clock clock;

    RankedRecruitment(JdbcClient jdbc, CourseRegistration courses) {
        this(jdbc, courses, java.time.Clock.system(ZoneId.of("Asia/Seoul")));
    }

    @org.springframework.beans.factory.annotation.Autowired
    RankedRecruitment(JdbcClient jdbc, CourseRegistration courses, java.time.Clock clock) {
        this.clock = clock;
        this.jdbc = jdbc;
        this.courses = courses;
    }

    record Draft(String title, String description, String category, String region, String address,
                 Integer price, LocalDateTime closesAt, Integer maxOpen, Method method, List<NewCandidate> candidates) {}
    record NewCandidate(String label, Integer minimum, Integer capacity, List<Session> sessions) {}
    record Request(List<Long> slotIds, boolean allowMove) {}
    record Recruitment(long host, int price, String state, LocalDateTime closesAt, int maxOpen, Method method) {}
    record Application(long id, Long slot, String state, boolean allowMove, LocalDateTime paymentDueAt) {}
    record CandidateView(Candidate candidate, String state, Integer occupied, Integer receiptPosition) {}
    record Event(Long fromSlot, Long toSlot, LocalDateTime at) {}
    record View(LocalDateTime closesAt, String state, boolean accepting, int maxOpen, Method method,
                List<CandidateView> candidates, Application application, List<Long> preferences,
                List<Event> history, String paymentState) {}
    record Mine(long id, long courseId, String title, String status, String category, String region, String hostName,
                LocalDateTime closesAt, LocalDateTime startsAt, LocalDateTime offerExpiresAt,
                LocalDateTime paymentDueAt, LocalDateTime decidedAt, String paymentState) {}

    LocalDateTime now() { return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul"))); }

    @Transactional
    public long create(long host, Draft draft) {
        requireHost(host);
        if (draft.price == null || draft.price < 0 || draft.method == null || draft.closesAt == null
                || !draft.closesAt.isAfter(now()) || draft.candidates == null || draft.candidates.isEmpty()
                || draft.candidates.size() > 5 || draft.maxOpen == null || draft.maxOpen < 1
                || draft.maxOpen > draft.candidates.size()) throw bad("모집 마감, 가격 또는 개설 반 수를 확인하세요.");
        List<List<Session>> timelines = new ArrayList<>();
        for (NewCandidate candidate : draft.candidates) {
            if (candidate == null || candidate.minimum == null || candidate.capacity == null
                    || candidate.minimum < 1 || candidate.capacity < candidate.minimum || candidate.capacity > 50
                    || candidate.sessions == null || candidate.sessions.isEmpty() || candidate.sessions.size() > 100) {
                throw bad("반별 인원은 1~50명, 회차는 1~100개 범위에서 설정하세요.");
            }
            required(candidate.label, 100);
            if (candidate.sessions.stream().anyMatch(s -> s == null || s.startsAt() == null || s.endsAt() == null
                    || !s.endsAt().isAfter(s.startsAt()) || !s.startsAt().isAfter(draft.closesAt))) {
                throw bad("모든 회차는 모집 마감 뒤에 시작하고, 종료는 시작보다 늦어야 합니다.");
            }
            List<Session> sorted = candidate.sessions.stream().sorted(Comparator.comparing(Session::startsAt)).toList();
            for (int i = 1; i < sorted.size(); i++) {
                if (sorted.get(i - 1).overlaps(sorted.get(i))) throw bad("한 반 안에서 회차가 겹칩니다.");
            }
            timelines.add(sorted);
        }
        int min = draft.candidates.stream().mapToInt(NewCandidate::minimum).min().orElseThrow();
        int max = draft.candidates.stream().mapToInt(NewCandidate::capacity).max().orElseThrow();
        long id = courses.insertCourse(host, new CourseController.CreateCourse(draft.title, draft.description,
                draft.category, draft.region, draft.address, draft.price, min, max, List.of()));
        jdbc.sql("""
                INSERT INTO ranked_recruitments(course_id, closes_at, max_open, method)
                VALUES (:id,:closes,:max,:method)
                """).param("id", id).param("closes", draft.closesAt).param("max", draft.maxOpen)
                .param("method", draft.method.name()).update();
        for (int i = 0; i < timelines.size(); i++) {
            List<Session> sessions = timelines.get(i);
            NewCandidate candidate = draft.candidates.get(i);
            var key = new GeneratedKeyHolder();
            jdbc.sql("""
                    INSERT INTO course_slots(course_id, starts_at, ends_at, decision_at)
                    VALUES (:id,:start,:end,:closes)
                    """).param("id", id).param("start", sessions.getFirst().startsAt())
                    .param("end", sessions.getLast().endsAt()).param("closes", draft.closesAt).update(key);
            long slot = key.getKey().longValue();
            jdbc.sql("""
                    INSERT INTO ranked_candidates(slot_id,label,minimum,capacity) VALUES (:slot,:label,:min,:max)
                    """).param("slot", slot).param("label", candidate.label.strip())
                    .param("min", candidate.minimum).param("max", candidate.capacity).update();
            for (int j = 0; j < sessions.size(); j++) {
                Session session = sessions.get(j);
                jdbc.sql("""
                        INSERT INTO ranked_sessions(slot_id,session_no,starts_at,ends_at)
                        VALUES (:slot,:number,:start,:end)
                        """).param("slot", slot).param("number", j + 1)
                        .param("start", session.startsAt()).param("end", session.endsAt()).update();
            }
        }
        return id;
    }

    @Transactional(readOnly = true)
    public View view(long course, Long viewer) {
        Recruitment recruitment = recruitment(course, false);
        if (recruitment == null) return null;
        List<Candidate> candidates = candidates(course);
        boolean accepting = "RECRUITING".equals(recruitment.state) && now().isBefore(recruitment.closesAt);
        Application application = viewer == null ? null : application(course, viewer);
        List<Choice> choices = application == null || "CANCELLED".equals(application.state)
                ? List.of() : choices(course, application.id);
        Map<Long, Integer> positions = new HashMap<>();
        if (accepting) for (Choice choice : choices) {
            int position = jdbc.sql("""
                    SELECT COUNT(*) FROM ranked_preferences p JOIN ranked_applications a ON a.id=p.application_id
                    WHERE p.slot_id=:slot AND p.id<=:receipt AND a.state='SUBMITTED'
                    """).param("slot", choice.slot()).param("receipt", choice.receipt()).query(Integer.class).single();
            positions.put(choice.slot(), position);
        }
        Map<Long, Candidate> byId = candidates.stream().collect(Collectors.toMap(Candidate::id, Function.identity()));
        List<CandidateView> views = jdbc.sql("""
                SELECT id,status,active_count FROM course_slots WHERE course_id=:id ORDER BY id
                """).param("id", course).query((rs, row) -> {
                    long id = rs.getLong("id");
                    return new CandidateView(byId.get(id), rs.getString("status"),
                            "RECRUITING".equals(recruitment.state) ? null : rs.getInt("active_count"),
                            positions.get(id));
                }).list();
        List<Event> history = application == null ? List.of() : jdbc.sql("""
                SELECT from_slot_id,to_slot_id,occurred_at FROM ranked_assignment_events
                WHERE application_id=:id ORDER BY id
                """).param("id", application.id).query((rs,row) -> new Event(
                    rs.getObject(1, Long.class), rs.getObject(2, Long.class),
                    rs.getObject(3, LocalDateTime.class))).list();
        String payment = application == null ? null : jdbc.sql("""
                SELECT state FROM ranked_payments WHERE application_id=:id
                """).param("id", application.id).query(String.class).optional().orElse(null);
        return new View(recruitment.closesAt, recruitment.state, accepting, recruitment.maxOpen,
                recruitment.method, views, application,
                choices.stream().sorted(Comparator.comparingInt(Choice::rank)).map(Choice::slot).toList(),
                history, payment);
    }

    List<Mine> mine(long user) {
        return jdbc.sql("""
                SELECT a.id, a.course_id, c.title, a.state, c.category, c.region, u.name,
                       r.closes_at, s.starts_at, a.payment_due_at, COALESCE(r.finalized_at,r.decided_at) AS decided_at,
                       p.state AS payment_state,
                       (SELECT MIN(o.expires_at) FROM ranked_offers o
                         WHERE o.application_id=a.id AND o.state='PENDING' AND o.expires_at>:now) AS offer_expires_at
                FROM ranked_applications a JOIN courses c ON c.id=a.course_id
                JOIN users u ON u.id=c.host_id JOIN ranked_recruitments r ON r.course_id=c.id
                LEFT JOIN course_slots s ON s.id=a.assigned_slot_id
                LEFT JOIN ranked_payments p ON p.application_id=a.id
                WHERE a.user_id=:user ORDER BY a.id DESC LIMIT 50
                """).param("user", user).param("now", now()).query((rs,row) -> new Mine(
                        rs.getLong("id"), rs.getLong("course_id"), rs.getString("title"), rs.getString("state"),
                        rs.getString("category"), rs.getString("region"), rs.getString("name"),
                        rs.getObject("closes_at", LocalDateTime.class), rs.getObject("starts_at", LocalDateTime.class),
                        rs.getObject("offer_expires_at", LocalDateTime.class), rs.getObject("payment_due_at", LocalDateTime.class),
                        rs.getObject("decided_at", LocalDateTime.class), rs.getString("payment_state"))).list();
    }

    @Transactional
    public void submit(long course, long user, Request request) {
        Recruitment recruitment = locked(course);
        if (!"RECRUITING".equals(recruitment.state) || !now().isBefore(recruitment.closesAt)) {
            throw conflict("모집이 마감되었습니다.");
        }
        if (recruitment.host == user) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        List<Long> ids = request.slotIds;
        Set<Long> valid = candidates(course).stream().map(Candidate::id).collect(Collectors.toSet());
        if (ids == null || ids.isEmpty() || new HashSet<>(ids).size() != ids.size() || !valid.containsAll(ids)) {
            throw bad("이 클래스에서 참석 가능한 반을 중복 없이 선택하세요.");
        }
        jdbc.sql("""
                INSERT INTO ranked_applications(course_id,user_id,allow_move,state)
                VALUES (:course,:user,:move,'SUBMITTED')
                ON DUPLICATE KEY UPDATE allow_move=:move,state='SUBMITTED'
                """).param("course", course).param("user", user).param("move", request.allowMove).update();
        long id = application(course, user).id;
        jdbc.sql("DELETE FROM ranked_preferences WHERE application_id=:id AND slot_id NOT IN (:slots)")
                .param("id", id).param("slots", ids).update();
        for (int i = 0; i < ids.size(); i++) {
            jdbc.sql("""
                    INSERT INTO ranked_preferences(application_id,slot_id,preference_rank)
                    VALUES (:id,:slot,:rank) ON DUPLICATE KEY UPDATE preference_rank=:rank
                    """).param("id", id).param("slot", ids.get(i)).param("rank", i + 1).update();
        }
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void decide(long course, Long actor) {
        Recruitment preview = recruitment(course, false);
        if (preview == null) throw missing();
        if (actor != null) {
            requireHost(actor);
            if (preview.host != actor) throw missing();
        }
        // Serialize decisions for this host before taking a course lock.
        jdbc.sql("SELECT id FROM users WHERE id=:id FOR UPDATE").param("id", preview.host).query(Long.class).single();
        Recruitment current = locked(course);
        LocalDateTime now = now();
        if (!"RECRUITING".equals(current.state)) return;
        if (now.isBefore(current.closesAt)) throw conflict("공통 마감 이후에 배정합니다.");
        List<Session> occupied = hostSessions(current.host, course);
        List<Candidate> possible = candidates(course).stream()
                .filter(c -> c.sessions().getFirst().startsAt().isAfter(now))
                .filter(c -> c.sessions().stream().noneMatch(s -> occupied.stream().anyMatch(s::overlaps))).toList();
        Plan plan = RankedAllocator.select(possible, choices(course, null), current.maxOpen, current.method);
        jdbc.sql("UPDATE ranked_recruitments SET decided_at=:now WHERE course_id=:id")
                .param("now", now).param("id", course).update();
        jdbc.sql("UPDATE courses SET status=:state WHERE id=:id")
                .param("id", course).param("state", plan.opened().isEmpty() ? "CANCELLED" : "CONFIRMED").update();
        jdbc.sql("UPDATE course_slots SET status='CLOSED' WHERE course_id=:id").param("id", course).update();
        jdbc.sql("UPDATE ranked_applications SET state=:state WHERE course_id=:id AND state='SUBMITTED'")
                .param("id", course).param("state", plan.opened().isEmpty() ? "UNPLACED" : "WAITING").update();
        for (long slot : plan.opened()) {
            jdbc.sql("UPDATE course_slots SET status='CONFIRMED' WHERE id=:id").param("id", slot).update();
        }
        jdbc.sql("""
                UPDATE ranked_applications a SET state='UNPLACED'
                WHERE a.course_id=:course AND a.state='WAITING' AND NOT EXISTS (
                    SELECT 1 FROM ranked_preferences p JOIN course_slots s ON s.id=p.slot_id
                    WHERE p.application_id=a.id AND s.status='CONFIRMED')
                """).param("course", course).update();
        Map<Long, Candidate> byId = possible.stream().collect(Collectors.toMap(Candidate::id, Function.identity()));
        for (Choice choice : plan.assigned()) {
            assign(choice.application(), byId.get(choice.slot()), current.price, now);
        }
        syncCounts(course);
    }

    @Transactional
    public void cancel(long course, long user) {
        Recruitment current = locked(course);
        Application app = application(course, user);
        if (app == null) throw missing();
        if ("CANCELLED".equals(app.state)) return;
        LocalDateTime now = now();
        if ("RECRUITING".equals(current.state) && !now.isBefore(current.closesAt)) {
            throw conflict("배정이 완료된 뒤 취소할 수 있습니다.");
        }
        if (app.slot != null && candidates(course).stream().anyMatch(c ->
                c.id() == app.slot && !now.isBefore(c.sessions().getFirst().startsAt()))) {
            throw conflict("첫 수업이 시작된 뒤에는 온라인 취소를 지원하지 않습니다.");
        }
        release(course, current, app, "CANCELLED", now);
    }

    @Transactional
    public void pay(long course, long user, boolean success) {
        Recruitment current = locked(course);
        Application app = application(course, user);
        if (app == null) throw missing();
        if ("REGISTERED".equals(app.state) && success) return;
        if (!"PAYMENT_PENDING".equals(app.state)) throw conflict("결제 대기 상태가 아닙니다.");
        LocalDateTime now = now();
        if (!now.isBefore(app.paymentDueAt) || !success) {
            release(course, current, app, "PAYMENT_FAILED", now);
            return;
        }
        jdbc.sql("UPDATE ranked_payments SET state='PAID' WHERE application_id=:id")
                .param("id", app.id).update();
        jdbc.sql("UPDATE ranked_applications SET state='REGISTERED',payment_due_at=NULL WHERE id=:id")
                .param("id", app.id).update();
    }

    @Transactional
    public void expire(long course) {
        Recruitment current = locked(course);
        LocalDateTime now = now();
        List<Application> expired = jdbc.sql("""
                SELECT id,assigned_slot_id,state,allow_move,payment_due_at FROM ranked_applications
                WHERE course_id=:id AND state='PAYMENT_PENDING' AND payment_due_at<=:now
                ORDER BY payment_due_at,id
                """).param("id", course).param("now", now).query(RankedRecruitment::mapApplication).list();
        for (Application app : expired) release(course, current, app, "PAYMENT_FAILED", now);
    }

    private void release(long course, Recruitment current, Application app, String state, LocalDateTime now) {
        jdbc.sql("""
                UPDATE ranked_applications SET state=:state,assigned_slot_id=NULL,payment_due_at=NULL WHERE id=:id
                """).param("id", app.id).param("state", state).update();
        if ("SUBMITTED".equals(app.state)) {
            jdbc.sql("DELETE FROM ranked_preferences WHERE application_id=:id").param("id", app.id).update();
        }
        if (app.slot == null) return;
        jdbc.sql("""
                UPDATE ranked_payments SET state=CASE WHEN state='PAID' THEN 'REFUNDED'
                    WHEN :state='PAYMENT_FAILED' THEN 'FAILED' ELSE 'VOID' END WHERE application_id=:id
                """).param("id", app.id).param("state", state).update();
        event(app.id, app.slot, null);
        Map<Long, Candidate> movable = new HashMap<>();
        Set<Long> opened = new HashSet<>(jdbc.sql("""
                SELECT id FROM course_slots WHERE course_id=:id AND status='CONFIRMED'
                """).param("id", course).query(Long.class).list());
        for (Candidate c : candidates(course)) {
            if (opened.contains(c.id()) && c.sessions().getFirst().startsAt().isAfter(now)) movable.put(c.id(), c);
        }
        if (movable.containsKey(app.slot)) {
            Map<Long, Seat> seats = jdbc.sql("""
                    SELECT id,assigned_slot_id,state,allow_move FROM ranked_applications
                    WHERE course_id=:id AND (payment_due_at IS NULL OR payment_due_at>:now)
                    """).param("id", course).param("now", now).query((rs,row) -> new Seat(rs.getLong(1), rs.getObject(2, Long.class),
                    rs.getString(3), rs.getBoolean(4))).list().stream()
                    .collect(Collectors.toMap(Seat::application, Function.identity()));
            for (Move move : RankedAllocator.refill(app.slot, movable.keySet(), choices(course, null), seats)) {
                if (move.from() == null) assign(move.application(), movable.get(move.to()), current.price, now);
                else {
                    jdbc.sql("""
                            UPDATE ranked_applications SET assigned_slot_id=:slot,
                                payment_due_at=LEAST(payment_due_at,:first) WHERE id=:id
                            """).param("id", move.application()).param("slot", move.to())
                            .param("first", movable.get(move.to()).sessions().getFirst().startsAt()).update();
                    event(move.application(), move.from(), move.to());
                }
            }
        }
        syncCounts(course);
    }

    private void assign(long app, Candidate candidate, int price, LocalDateTime now) {
        LocalDateTime first = candidate.sessions().getFirst().startsAt();
        LocalDateTime due = now.plusHours(24).isBefore(first) ? now.plusHours(24) : first;
        jdbc.sql("""
                UPDATE ranked_applications SET assigned_slot_id=:slot,state='PAYMENT_PENDING',payment_due_at=:due
                WHERE id=:id
                """).param("slot", candidate.id()).param("id", app).param("due", due).update();
        jdbc.sql("INSERT INTO ranked_payments(application_id,amount,state) VALUES (:id,:amount,'PENDING')")
                .param("id", app).param("amount", price).update();
        event(app, null, candidate.id());
    }

    private void event(long app, Long from, Long to) {
        jdbc.sql("""
                INSERT INTO ranked_assignment_events(application_id,from_slot_id,to_slot_id,occurred_at) VALUES (:id,:from,:to,:at)
                """).param("id", app).param("from", from, Types.BIGINT).param("to", to, Types.BIGINT).param("at",now()).update();
    }

    private void syncCounts(long course) {
        jdbc.sql("""
                UPDATE course_slots s SET active_count=(SELECT COUNT(*) FROM ranked_applications a
                    WHERE a.assigned_slot_id=s.id) WHERE s.course_id=:id
                """).param("id", course).update();
    }

    private Recruitment locked(long course) {
        Recruitment recruitment = recruitment(course, true);
        if (recruitment == null) throw missing();
        return recruitment;
    }

    private Recruitment recruitment(long course, boolean lock) {
        return jdbc.sql("""
                SELECT c.host_id,c.price,c.status,r.closes_at,r.max_open,r.method
                FROM courses c JOIN ranked_recruitments r ON r.course_id=c.id WHERE c.id=:id
                """ + (lock ? " FOR UPDATE" : "")).param("id", course)
                .query((rs,row) -> new Recruitment(rs.getLong(1), rs.getInt(2), rs.getString(3),
                        rs.getObject(4, LocalDateTime.class), rs.getInt(5), Method.valueOf(rs.getString(6))))
                .optional().orElse(null);
    }

    private Application application(long course, long user) {
        return jdbc.sql("""
                SELECT id,assigned_slot_id,state,allow_move,payment_due_at FROM ranked_applications
                WHERE course_id=:course AND user_id=:user
                """).param("course", course).param("user", user).query(RankedRecruitment::mapApplication)
                .optional().orElse(null);
    }

    private static Application mapApplication(ResultSet rs, int row) throws SQLException {
        return new Application(rs.getLong(1), rs.getObject(2, Long.class), rs.getString(3),
                rs.getBoolean(4), rs.getObject(5, LocalDateTime.class));
    }

    private List<Choice> choices(long course, Long app) {
        return jdbc.sql("""
                SELECT p.id,p.application_id,p.slot_id,p.preference_rank FROM ranked_preferences p
                JOIN ranked_applications a ON a.id=p.application_id
                WHERE a.course_id=:id AND a.state NOT IN ('CANCELLED','PAYMENT_FAILED')
                """ + (app == null ? "" : " AND a.id=:app") + " ORDER BY p.id")
                .param("id", course).params(app == null ? Map.of() : Map.of("app", app))
                .query((rs,row) -> new Choice(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4))).list();
    }

    List<Candidate> candidates(long course) {
        Map<Long, List<Session>> sessions = new HashMap<>();
        jdbc.sql("""
                SELECT s.slot_id,s.starts_at,s.ends_at FROM ranked_sessions s
                JOIN course_slots c ON c.id=s.slot_id WHERE c.course_id=:id ORDER BY s.session_no
                """).param("id", course).query((rs,row) -> {
                    sessions.computeIfAbsent(rs.getLong(1), ignored -> new ArrayList<>())
                            .add(new Session(rs.getObject(2, LocalDateTime.class), rs.getObject(3, LocalDateTime.class)));
                    return true;
                }).list();
        return jdbc.sql("""
                SELECT r.slot_id,r.label,r.minimum,r.capacity FROM ranked_candidates r
                JOIN course_slots s ON s.id=r.slot_id WHERE s.course_id=:id ORDER BY r.slot_id
                """).param("id", course).query((rs,row) -> new Candidate(rs.getLong(1), rs.getString(2),
                        rs.getInt(3), rs.getInt(4), sessions.get(rs.getLong(1)))).list();
    }

    private List<Session> hostSessions(long host, long course) {
        return jdbc.sql("""
                SELECT COALESCE(r.starts_at,s.starts_at),COALESCE(r.ends_at,s.ends_at)
                FROM course_slots s JOIN courses c ON c.id=s.course_id
                LEFT JOIN ranked_sessions r ON r.slot_id=s.id
                WHERE c.host_id=:host AND c.id<>:course AND s.status IN ('CONFIRMED','AWAITING_HOST')
                """).param("host", host).param("course", course).query((rs,row) ->
                    new Session(rs.getObject(1, LocalDateTime.class), rs.getObject(2, LocalDateTime.class))).list();
    }

    private void requireHost(long id) {
        boolean host = jdbc.sql("SELECT EXISTS(SELECT 1 FROM users WHERE id=:id AND role='HOST')")
                .param("id", id).query(Boolean.class).single();
        if (!host) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
    static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND); }
}
