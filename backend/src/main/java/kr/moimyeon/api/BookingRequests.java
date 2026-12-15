package kr.moimyeon.api;

import java.time.*;
import java.time.temporal.ChronoUnit;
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
import static kr.moimyeon.api.InstructorProfiles.text;

/**
 * 섭외 요청 생성·취소·조회 (요구서 6-2, 6-4 섭외자 취소, 결정 005·009·010·014).
 * <ul>
 *   <li>생성: 강사 행을 잠근 뒤(결정 006) 희망 일정마다 InstructorSchedule.check 로 다시 검사한다. 하나라도 안 되면 409 + 일정별 사유.
 *       대기 중인 요청은 시간을 잡지 않는다(결정 005 D4).</li>
 *   <li>같은 섭외자 → 같은 강사 대기 요청은 1건(코드 검사 + DB 유니크 키).</li>
 *   <li>응답 기한이 지났는데 아직 PENDING 인 요청은, 그 요청을 건드리는 순간 서버가 EXPIRED 로 바꾼다(결정 005 D6, 014 D).</li>
 * </ul>
 */
@Service
class BookingRequests {
    static final String REASON_DEADLINE = "RESPONSE_DEADLINE";
    static final String REASON_REQUEST_CANCELLED = "REQUEST_CANCELLED";
    static final String REASON_REQUEST_EXPIRED = "REQUEST_EXPIRED";
    static final Map<RequestStatus, String> LABELS = Map.of(RequestStatus.PENDING, "응답 대기", RequestStatus.ACCEPTED, "확정",
            RequestStatus.DECLINED, "거절", RequestStatus.EXPIRED, "만료", RequestStatus.CLOSED_BY_CONFLICT, "자동 마감",
            RequestStatus.CANCELLED_BY_CLIENT, "취소");

    private final JdbcClient jdbc;
    private final BookingPolicy policy;
    private final Clock clock;
    private final InstructorCatalog catalog;
    private final InstructorProfiles profiles;
    private final InstructorSchedules schedules;
    private final TransactionTemplate tx;

    BookingRequests(JdbcClient jdbc, BookingPolicy policy, Clock clock, InstructorCatalog catalog, InstructorProfiles profiles,
                    InstructorSchedules schedules, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.clock = clock;
        this.catalog = catalog;
        this.profiles = profiles;
        this.schedules = schedules;
        this.tx = InstructorLock.readCommitted(transactions);
    }

    record SlotInput(LocalDateTime startsAt, LocalDateTime endsAt) {}
    record Input(Long instructorId, String orgName, String contactName, String contactPhone, String topic, String requestNote,
                 String audience, Integer expectedHeadcount, String sido, String sigungu, String addressDetail, Integer budget,
                 List<SlotInput> slots) {}
    /** 409 본문의 conflicts 항목. reason 은 결정 009 의 네 가지 중 하나(무엇과 겹쳤는지는 숨김). */
    record SlotProblem(int rank, LocalDateTime startsAt, LocalDateTime endsAt, String code, String reason) {}
    record PendingExists(long requestId) {}
    /** nowAvailable·unavailableReason 은 강사 요청함의 대기 요청에서만 채운다(결정 007 D13 "지금은 불가" 표시). */
    record SlotView(long id, int rank, LocalDateTime startsAt, LocalDateTime endsAt, String status, Boolean nowAvailable, String unavailableReason) {}
    record Summary(long id, long instructorId, String instructorName, String orgName, String topic, String status, String statusLabel,
                   String statusReason, LocalDateTime responseDueAt, LocalDateTime createdAt, List<SlotView> slots) {}
    record Page(List<Summary> items, Long nextCursor) {}
    record Detail(long id, long instructorId, String instructorName, long clientId, String orgName, String contactName, String contactPhone,
                  String topic, String requestNote, String audience, int expectedHeadcount, String sido, String sidoName, String sigungu,
                  String addressDetail, Integer budget, String status, String statusLabel,
                  /** 섭외자에게 보여 줄 "왜 안 됐는지"(요구서 6-5). 대기·확정이면 null */ String statusReason, LocalDateTime responseDueAt,
                  String declineReason, String declineNote, LocalDateTime respondedAt, LocalDateTime createdAt, List<SlotView> slots,
                  /** 확정이면 확정 일정 */ InstructorSchedules.BookingView booking,
                  /** 확정된 요청을 보낸 섭외자에게만(결정 009). 그 밖에는 null */ InstructorProfiles.Contact instructorContact) {}

    static final Map<DeclineReason, String> DECLINE_LABELS = Map.of(DeclineReason.SCHEDULE, "일정 불가", DeclineReason.TOPIC_MISMATCH, "주제 불일치",
            DeclineReason.TERMS_MISMATCH, "조건 불일치", DeclineReason.OTHER, "기타");

    static String statusReason(String status, String declineReason) {
        return switch (RequestStatus.valueOf(status)) {
            case PENDING, ACCEPTED -> null;
            case DECLINED -> "강사가 거절했습니다: " + DECLINE_LABELS.get(DeclineReason.valueOf(declineReason));
            case EXPIRED -> "응답 기한이 지났습니다.";
            case CLOSED_BY_CONFLICT -> "강사가 같은 시간의 다른 강의를 확정했습니다.";
            case CANCELLED_BY_CLIENT -> "요청을 취소했습니다.";
        };
    }

    // ---------- 생성 ----------

    Detail create(long clientId, Input in) {
        Valid v = validate(clientId, in);
        long id = tx.execute(status -> {
            InstructorLock.lock(jdbc, v.instructorId);
            if (!profiles.exists(v.instructorId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "강사를 찾을 수 없습니다.");
            LocalDateTime now = now();
            // 같은 강사에게 대기 중인 요청: 기한이 지났으면 지금 만료시키고, 아니면 409 (결정 005 D5)
            for (long pending : jdbc.sql("SELECT id FROM booking_requests WHERE client_id = :c AND instructor_id = :i AND status = 'PENDING' ORDER BY id FOR UPDATE")
                    .param("c", clientId).param("i", v.instructorId).query(Long.class).list()) {
                if (!expireIfOverdue(pending, now)) throw pendingExists(pending);
            }
            List<SlotProblem> problems = problems(v.instructorId, v.slots);
            if (!problems.isEmpty()) throw new ApiErrors.Conflict("선택한 희망 일정 중 요청할 수 없는 시간이 있습니다. 강사 일정을 다시 확인하세요.", problems);
            LocalDateTime earliest = v.slots.stream().map(TimeRange::start).min(Comparator.naturalOrder()).orElseThrow();
            LocalDateTime due = min(now.plus(policy.responseDeadline()), earliest);
            var keys = new GeneratedKeyHolder();
            try {
                jdbc.sql("""
                        INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,request_note,audience,
                          expected_headcount,sido,sigungu,address_detail,budget,status,response_due_at,created_at,updated_at)
                        VALUES(:c,:i,:org,:name,:phone,:topic,:note,:audience,:headcount,:sido,:sigungu,:address,:budget,'PENDING',:due,:now,:now)""")
                        .param("c", clientId).param("i", v.instructorId).param("org", v.orgName).param("name", v.contactName)
                        .param("phone", v.contactPhone).param("topic", v.topic).param("note", v.requestNote).param("audience", v.audience)
                        .param("headcount", v.headcount).param("sido", v.sido).param("sigungu", v.sigungu).param("address", v.address)
                        .param("budget", v.budget).param("due", due).param("now", now).update(keys, "id");
            } catch (DuplicateKeyException race) {
                // 강사 행 잠금 아래라 오지 않아야 하지만, 오면 DB 유니크 키(uk_one_pending)가 막은 것이다.
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이 강사에게 응답을 기다리는 요청이 이미 있습니다.");
            }
            long request = keys.getKey().longValue();
            BookingHistory.write(jdbc, EntityType.REQUEST, request, null, RequestStatus.PENDING, null, ActorType.CLIENT, clientId, now);
            for (int rank = 1; rank <= v.slots.size(); rank++) {
                TimeRange r = v.slots.get(rank - 1);
                var slotKey = new GeneratedKeyHolder();
                jdbc.sql("""
                        INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at,status,created_at,updated_at)
                        VALUES(:r,:i,:rank,:s,:e,'OPEN',:now,:now)""")
                        .param("r", request).param("i", v.instructorId).param("rank", rank).param("s", r.start()).param("e", r.end())
                        .param("now", now).update(slotKey, "id");
                BookingHistory.write(jdbc, EntityType.SLOT, slotKey.getKey().longValue(), null, SlotStatus.OPEN, null, ActorType.CLIENT, clientId, now);
            }
            return request;
        });
        return clientDetail(clientId, id);
    }

    /** 희망 일정마다 지금 요청할 수 있는지. 강사 행 잠금 안에서 부른다. */
    private List<SlotProblem> problems(long instructor, List<TimeRange> slots) {
        LocalDate from = slots.stream().map(r -> r.start().toLocalDate()).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = slots.stream().map(r -> r.end().toLocalDate()).max(Comparator.naturalOrder()).orElseThrow();
        InstructorSchedule schedule = schedules.load(instructor, from, to);
        var out = new ArrayList<SlotProblem>();
        for (int i = 0; i < slots.size(); i++) {
            TimeRange r = slots.get(i);
            int rank = i + 1;
            schedule.check(r).ifPresent(reason -> out.add(new SlotProblem(rank, r.start(), r.end(), reason.name(), reason.label)));
        }
        return out;
    }

    private static ApiErrors.Conflict pendingExists(long requestId) {
        return new ApiErrors.Conflict("이 강사에게 응답을 기다리는 요청이 이미 있습니다. 그 요청을 취소하거나 응답을 기다려 주세요.",
                List.of(new PendingExists(requestId)));
    }

    // ---------- 취소 (섭외자, 응답 전만) ----------

    Detail cancel(long clientId, long requestId) {
        long instructor = owned(requestId, "client_id", clientId);
        Boolean expired = tx.execute(status -> {
            InstructorLock.lock(jdbc, instructor);                       // 잠금 순서: 강사 → 요청 (결정 006)
            RequestStatus current = lockRequest(requestId);
            LocalDateTime now = now();
            if (current != RequestStatus.PENDING)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 '" + LABELS.get(current) + "' 상태인 요청은 취소할 수 없습니다.");
            if (expireIfOverdue(requestId, now)) return true;
            moveRequest(requestId, RequestStatus.PENDING, RequestStatus.CANCELLED_BY_CLIENT, null, ActorType.CLIENT, clientId, now, false);
            releaseOpenSlots(requestId, REASON_REQUEST_CANCELLED, ActorType.CLIENT, clientId, now);
            return false;
        });
        if (Boolean.TRUE.equals(expired)) throw new ResponseStatusException(HttpStatus.CONFLICT, "응답 기한이 지나 만료된 요청입니다.");
        return clientDetail(clientId, requestId);
    }

    /**
     * 기한이 지난 PENDING 요청이면 EXPIRED 로 바꾸고 true. 강사 행과 요청 행을 잠근 트랜잭션 안에서만 부른다.
     * 6b 만료 스케줄러도 같은 전이를 쓴다.
     */
    boolean expireIfOverdue(long requestId, LocalDateTime now) {
        var due = jdbc.sql("SELECT response_due_at FROM booking_requests WHERE id = :id AND status = 'PENDING'")
                .param("id", requestId).query(LocalDateTime.class).optional();
        if (due.isEmpty() || due.get().isAfter(now)) return false;
        moveRequest(requestId, RequestStatus.PENDING, RequestStatus.EXPIRED, REASON_DEADLINE, ActorType.SYSTEM, null, now, false);
        releaseOpenSlots(requestId, REASON_REQUEST_EXPIRED, ActorType.SYSTEM, null, now);
        return true;
    }

    /** 조건부 UPDATE(결정 010). 바뀐 행이 없으면 잠금 규칙이 깨진 것이므로 바로 실패. */
    void moveRequest(long id, RequestStatus from, RequestStatus to, String reason, ActorType actor, Long actorId,
                             LocalDateTime now, boolean responded) {
        BookingTypes.requireRequestTransition(from, to);
        int changed = jdbc.sql("UPDATE booking_requests SET status = :to, updated_at = :now" + (responded ? ", responded_at = :now" : "")
                        + " WHERE id = :id AND status = :from")
                .param("to", to.name()).param("now", now).param("id", id).param("from", from.name()).update();
        if (changed != 1) throw new IllegalStateException("request " + id + " was not " + from);
        BookingHistory.write(jdbc, EntityType.REQUEST, id, from, to, reason, actor, actorId, now);
    }

    void releaseOpenSlots(long requestId, String reason, ActorType actor, Long actorId, LocalDateTime now) {
        var open = jdbc.sql("SELECT id FROM booking_request_slots WHERE request_id = :r AND status = 'OPEN' ORDER BY id")
                .param("r", requestId).query(Long.class).list();
        BookingTypes.requireSlotTransition(SlotStatus.OPEN, SlotStatus.RELEASED);
        for (long slot : open) {
            int changed = jdbc.sql("UPDATE booking_request_slots SET status = 'RELEASED', updated_at = :now WHERE id = :id AND status = 'OPEN'")
                    .param("now", now).param("id", slot).update();
            if (changed != 1) throw new IllegalStateException("slot " + slot + " was not OPEN");
            BookingHistory.write(jdbc, EntityType.SLOT, slot, SlotStatus.OPEN, SlotStatus.RELEASED, reason, actor, actorId, now);
        }
    }

    RequestStatus lockRequest(long id) {
        return RequestStatus.valueOf(jdbc.sql("SELECT status FROM booking_requests WHERE id = :id FOR UPDATE").param("id", id)
                .query(String.class).single());
    }

    /** 요청의 강사 id. 본인 요청이 아니면 404(있는지도 알리지 않는다). */
    long owned(long requestId, String column, long userId) {
        return jdbc.sql("SELECT instructor_id FROM booking_requests WHERE id = :id AND " + column + " = :u")
                .param("id", requestId).param("u", userId).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "요청을 찾을 수 없습니다."));
    }

    // ---------- 조회 ----------

    /** 보낸 요청(섭외자). 최신순, before 커서. */
    Page sent(long clientId, String status, Long before) {
        return page("r.client_id = :u", clientId, statusFilter(status), before, false);
    }

    /** 받은 요청(강사). box: PENDING 응답 필요 / ACCEPTED 확정 / PAST 지난 요청(나머지 끝 상태). */
    Page received(long instructorId, String box, Long before) {
        List<String> statuses = switch (box == null ? "PENDING" : box.strip()) {
            case "PENDING" -> List.of("PENDING");
            case "ACCEPTED" -> List.of("ACCEPTED");
            case "PAST" -> List.of("DECLINED", "EXPIRED", "CLOSED_BY_CONFLICT", "CANCELLED_BY_CLIENT");
            default -> throw bad("요청함 구분은 PENDING, ACCEPTED, PAST 중 하나입니다.");
        };
        return page("r.instructor_id = :u", instructorId, statuses, before, true);
    }

    Detail clientDetail(long clientId, long requestId) {
        owned(requestId, "client_id", clientId);
        Detail d = detail(requestId, false);
        if (!"ACCEPTED".equals(d.status())) return d;
        var contact = jdbc.sql("SELECT contact_phone, contact_email FROM instructor_profiles WHERE user_id = :i").param("i", d.instructorId())
                .query((rs, n) -> new InstructorProfiles.Contact(rs.getString(1), rs.getString(2))).single();
        return withContact(d, contact);
    }

    Detail instructorDetail(long instructorId, long requestId) {
        owned(requestId, "instructor_id", instructorId);
        return detail(requestId, true);
    }

    private List<String> statusFilter(String status) {
        if (status == null || status.isBlank()) return null;
        try { return List.of(RequestStatus.valueOf(status.strip()).name()); }
        catch (IllegalArgumentException e) { throw bad("알 수 없는 요청 상태입니다: " + status.strip()); }
    }

    private Page page(String owner, long userId, List<String> statuses, Long before, boolean instructorView) {
        if (before != null && before < 1) throw bad("페이지 위치를 확인하세요.");
        int size = policy.pageSize();
        var params = new HashMap<String, Object>();
        params.put("u", userId);
        params.put("before", before == null ? Long.MAX_VALUE : before);
        params.put("limit", size + 1);
        String filter = "";
        if (statuses != null) { filter = " AND r.status IN (:statuses)"; params.put("statuses", statuses); }
        var rows = jdbc.sql("""
                SELECT r.id, r.instructor_id, u.name, r.org_name, r.topic, r.status, r.response_due_at, r.created_at, r.decline_reason
                FROM booking_requests r JOIN users u ON u.id = r.instructor_id
                WHERE %s AND r.id < :before%s ORDER BY r.id DESC LIMIT :limit""".formatted(owner, filter))
                .params(params).query((rs, n) -> new Object[] {rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getObject(7, LocalDateTime.class), rs.getObject(8, LocalDateTime.class), rs.getString(9)}).list();
        Long next = rows.size() > size ? (Long) rows.get(size - 1)[0] : null;
        if (rows.size() > size) rows = rows.subList(0, size);
        var slots = slots(rows.stream().map(r -> (Long) r[0]).toList(), instructorView);
        var items = rows.stream().map(r -> new Summary((Long) r[0], (Long) r[1], (String) r[2], (String) r[3], (String) r[4], (String) r[5],
                LABELS.get(RequestStatus.valueOf((String) r[5])), statusReason((String) r[5], (String) r[8]), (LocalDateTime) r[6], (LocalDateTime) r[7],
                slots.getOrDefault((Long) r[0], List.of()))).toList();
        return new Page(items, next);
    }

    private Detail detail(long id, boolean instructorView) {
        var slots = slots(List.of(id), instructorView).getOrDefault(id, List.of());
        return jdbc.sql("""
                SELECT r.*, u.name AS instructor_name FROM booking_requests r JOIN users u ON u.id = r.instructor_id WHERE r.id = :id""")
                .param("id", id).query((rs, n) -> new Detail(rs.getLong("id"), rs.getLong("instructor_id"), rs.getString("instructor_name"),
                        rs.getLong("client_id"), rs.getString("org_name"), rs.getString("contact_name"), rs.getString("contact_phone"),
                        rs.getString("topic"), rs.getString("request_note"), rs.getString("audience"), rs.getInt("expected_headcount"),
                        rs.getString("sido"), catalog.sidoLabel(rs.getString("sido")), rs.getString("sigungu"), rs.getString("address_detail"),
                        (Integer) rs.getObject("budget", Integer.class), rs.getString("status"),
                        LABELS.get(RequestStatus.valueOf(rs.getString("status"))), statusReason(rs.getString("status"), rs.getString("decline_reason")),
                        rs.getObject("response_due_at", LocalDateTime.class),
                        rs.getString("decline_reason"), rs.getString("decline_note"), rs.getObject("responded_at", LocalDateTime.class),
                        rs.getObject("created_at", LocalDateTime.class), slots, booking(id), null)).single();
    }

    private InstructorSchedules.BookingView booking(long requestId) {
        return jdbc.sql("SELECT id, starts_at, ends_at, status FROM bookings WHERE request_id = :r").param("r", requestId)
                .query((rs, n) -> new InstructorSchedules.BookingView(rs.getLong(1), rs.getObject(2, LocalDateTime.class),
                        rs.getObject(3, LocalDateTime.class), rs.getString(4))).optional().orElse(null);
    }

    private static Detail withContact(Detail d, InstructorProfiles.Contact c) {
        return new Detail(d.id(), d.instructorId(), d.instructorName(), d.clientId(), d.orgName(), d.contactName(), d.contactPhone(), d.topic(),
                d.requestNote(), d.audience(), d.expectedHeadcount(), d.sido(), d.sidoName(), d.sigungu(), d.addressDetail(), d.budget(),
                d.status(), d.statusLabel(), d.statusReason(), d.responseDueAt(), d.declineReason(), d.declineNote(), d.respondedAt(),
                d.createdAt(), d.slots(), d.booking(), c);
    }

    /** 요청별 희망 일정. 강사 화면의 대기 요청이면 지금 수락할 수 있는지도 계산한다(수락과 같은 검사, 강사 본인이므로 사유를 그대로 보여 준다). */
    private Map<Long, List<SlotView>> slots(List<Long> requestIds, boolean instructorView) {
        if (requestIds.isEmpty()) return Map.of();
        record Row(long request, long instructor, String requestStatus, long id, int rank, LocalDateTime s, LocalDateTime e, String status) {}
        var rows = jdbc.sql("""
                SELECT s.request_id, s.instructor_id, r.status AS request_status, s.id, s.preference_rank, s.starts_at, s.ends_at, s.status
                FROM booking_request_slots s JOIN booking_requests r ON r.id = s.request_id
                WHERE s.request_id IN (:ids) ORDER BY s.request_id, s.preference_rank""").param("ids", requestIds)
                .query((rs, n) -> new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getInt(5),
                        rs.getObject(6, LocalDateTime.class), rs.getObject(7, LocalDateTime.class), rs.getString(8))).list();
        Map<Long, InstructorSchedule> schedulesByInstructor = new HashMap<>();
        if (instructorView) {
            var pending = rows.stream().filter(r -> "PENDING".equals(r.requestStatus()) && "OPEN".equals(r.status())).toList();
            if (!pending.isEmpty()) {
                LocalDate from = pending.stream().map(r -> r.s().toLocalDate()).min(Comparator.naturalOrder()).orElseThrow();
                LocalDate to = pending.stream().map(r -> r.e().toLocalDate()).max(Comparator.naturalOrder()).orElseThrow();
                schedulesByInstructor.putAll(schedules.loadMany(pending.stream().map(Row::instructor).distinct().toList(), from, to));
            }
        }
        var out = new LinkedHashMap<Long, List<SlotView>>();
        for (Row r : rows) {
            Boolean ok = null;
            String why = null;
            if (instructorView && "PENDING".equals(r.requestStatus()) && "OPEN".equals(r.status())) {
                var reason = schedulesByInstructor.get(r.instructor()).checkIgnoringLeadTime(new TimeRange(r.s(), r.e()));
                ok = reason.isEmpty();
                why = reason.map(x -> x.label).orElse(null);
            }
            out.computeIfAbsent(r.request(), k -> new ArrayList<>()).add(new SlotView(r.id(), r.rank(), r.s(), r.e(), r.status(), ok, why));
        }
        return out;
    }

    // ---------- 입력 검증 ----------

    private record Valid(long instructorId, String orgName, String contactName, String contactPhone, String topic, String requestNote,
                         String audience, int headcount, String sido, String sigungu, String address, Integer budget, List<TimeRange> slots) {}

    private Valid validate(long clientId, Input in) {
        if (in == null) throw bad("요청 내용을 입력하세요.");
        if (in.instructorId() == null || in.instructorId() < 1) throw bad("강사를 고르세요.");
        if (in.instructorId() == clientId) throw bad("자기 자신에게는 섭외 요청을 보낼 수 없습니다.");
        String org = text(in.orgName(), 100, "기관·단체명");
        String name = text(in.contactName(), 50, "담당자 이름");
        String phone = text(in.contactPhone(), 20, "담당자 연락처");
        if (!phone.matches("[+0-9() -]{7,20}")) throw bad("담당자 연락처 형식을 확인하세요.");
        String topic = text(in.topic(), 200, "강의 주제");
        String note = in.requestNote() == null || in.requestNote().isBlank() ? null : in.requestNote().strip();
        if (note != null && note.length() > 2000) throw bad("요청 사항은 2000자까지 입력할 수 있습니다.");
        String audience = text(in.audience(), 100, "교육 대상");
        Integer headcount = in.expectedHeadcount();
        if (headcount == null || headcount < 1 || headcount > 100_000) throw bad("예상 인원을 1명 이상으로 입력하세요.");
        String sido = in.sido() == null ? null : in.sido().strip();
        if (!catalog.knownSido(sido)) throw bad("강의 장소의 시/도를 목록에서 고르세요.");
        String sigungu = text(in.sigungu(), 30, "강의 장소의 시/군/구");
        String address = text(in.addressDetail(), 255, "상세 주소");
        Integer budget = in.budget();
        if (budget != null && budget < 0) throw bad("예산은 0원 이상으로 입력하세요.");
        List<SlotInput> raw = in.slots();
        if (raw == null || raw.isEmpty()) throw bad("희망 일정을 하나 이상 고르세요.");
        if (raw.size() > policy.maxPreferredSlots()) throw bad("희망 일정은 " + policy.maxPreferredSlots() + "개까지 고를 수 있습니다.");
        var slots = new ArrayList<TimeRange>();
        for (SlotInput s : raw) {
            if (s == null || s.startsAt() == null || s.endsAt() == null) throw bad("희망 일정의 시작·종료 시각을 입력하세요.");
            if (!s.startsAt().truncatedTo(ChronoUnit.MINUTES).equals(s.startsAt()) || !s.endsAt().truncatedTo(ChronoUnit.MINUTES).equals(s.endsAt()))
                throw bad("희망 일정은 분 단위로 입력하세요.");
            if (!s.endsAt().isAfter(s.startsAt())) throw bad("희망 일정의 종료 시각은 시작 시각보다 늦어야 합니다.");
            TimeRange r = new TimeRange(s.startsAt(), s.endsAt());
            for (int i = 0; i < slots.size(); i++)
                if (slots.get(i).overlaps(r)) throw bad("희망 일정 " + (i + 1) + "순위와 " + (slots.size() + 1) + "순위가 겹칩니다.");
            slots.add(r);
        }
        return new Valid(in.instructorId(), org, name, phone, topic, note, audience, headcount, sido, sigungu, address, budget, List.copyOf(slots));
    }

    LocalDateTime now() { return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS); }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) { return a.isBefore(b) ? a : b; }
}
