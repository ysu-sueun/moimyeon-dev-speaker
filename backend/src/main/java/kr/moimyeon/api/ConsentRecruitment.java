package kr.moimyeon.api;

import java.sql.Types;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static kr.moimyeon.api.RankedAllocator.*;
import static kr.moimyeon.api.RankedRecruitment.bad;
import static kr.moimyeon.api.RankedRecruitment.conflict;

@Service
class ConsentRecruitment {
    private final JdbcClient jdbc;
    private final RankedRecruitment legacy;
    private final Clock clock;
    private final PaymentJournal payments;

    ConsentRecruitment(JdbcClient jdbc, RankedRecruitment legacy, Clock clock) {
        this(jdbc, legacy, clock, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    ConsentRecruitment(JdbcClient jdbc, RankedRecruitment legacy, Clock clock, PaymentJournal payments) {
        this.payments = payments;
        this.jdbc = jdbc;
        this.legacy = legacy;
        this.clock = clock;
    }

    record Request(List<Long> slotIds, List<Long> autoConfirmSlotIds, boolean allowMove,
                   boolean receiveProposals, boolean mockPrepay) {}
    record Settings(List<Long> autoConfirmSlotIds, boolean allowMove, boolean receiveProposals) {}
    record Response(long offerId, boolean accept) {}
    record Recruitment(long host, int price, String phase, LocalDateTime closes, int limit, Method method) {}
    record Applicant(long id, Long slot, String state, boolean allowMove, boolean receiveProposals) {}
    record Preference(long receipt, long app, long slot, int rank, boolean auto, boolean withdrawn) {
        Choice choice() { return new Choice(receipt, app, slot, rank); }
    }
    record Offer(long id, long app, Long source, long target, LocalDateTime due) {}
    record CandidateView(Candidate candidate, String state, int occupied, Integer receiptPosition,
                         LocalDateTime refillClosesAt, int reserved, String decisionReason, boolean refillClosed) {}
    record ApplicationView(Long slot, String state, boolean allowMove, boolean receiveProposals) {}
    record OfferView(long id, long target, LocalDateTime expiresAt) {}
    record View(LocalDateTime closesAt, String state, boolean accepting, int maxOpen, Method method,
                List<CandidateView> candidates, ApplicationView application, List<Long> preferences,
                List<Long> autoConfirmSlotIds, List<Long> withdrawnSlotIds, List<RankedRecruitment.Event> history,
                String paymentState, boolean consentFlow, List<OfferView> offers,
                List<Long> recommendations, boolean canJoinLate) {}

    LocalDateTime now() { return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul"))); }

    boolean supports(long course) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM ranked_recruitments WHERE course_id=:id AND flow_version=2)")
                .param("id", course).query(Boolean.class).single();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long create(long host, RankedRecruitment.Draft draft) {
        if (draft.candidates() != null && draft.closesAt() != null) {
            for (var band : draft.candidates()) {
                if (band != null && band.sessions() != null && !band.sessions().isEmpty()) {
                    var first = band.sessions().stream().filter(Objects::nonNull)
                            .map(Session::startsAt).filter(Objects::nonNull).min(LocalDateTime::compareTo).orElse(null);
                    if (first != null && draft.closesAt().plusHours(1).isAfter(
                            first.toLocalDate().minusDays(1).atTime(18, 0))) {
                        throw bad("모집 마감은 첫 수업 전날 18시보다 최소 1시간 빨라야 합니다.");
                    }
                }
            }
        }
        long id = legacy.create(host, draft);
        jdbc.sql("UPDATE ranked_recruitments SET flow_version=2,phase='RECRUITING' WHERE course_id=:id")
                .param("id", id).update();
        return id;
    }

    @Transactional(readOnly = true)
    public View view(long course, Long user) {
        Recruitment recruitment = read(course);
        Applicant app = user == null ? null : applicant(course, user);
        var prefs = app == null ? List.<Preference>of() : preferences(course).stream()
                .filter(p -> p.app == app.id).toList();
        var states = states(course);
        var counts = counts(course);
        var reserved = pending(course).stream().collect(Collectors.groupingBy(Offer::target, Collectors.counting()));
        var notes = jdbc.sql("SELECT n.slot_id,n.reason FROM ranked_decision_notes n JOIN course_slots s ON s.id=n.slot_id WHERE s.course_id=:id")
                .param("id", course).query((rs,row) -> Map.entry(rs.getLong(1),rs.getString(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
        List<CandidateView> bands = legacy.candidates(course).stream().map(c -> new CandidateView(
                c, states.get(c.id()), counts.getOrDefault(c.id(), 0), null, ConsentPolicy.cutoff(c),
                reserved.getOrDefault(c.id(), 0L).intValue(), notes.get(c.id()),
                !now().isBefore(ConsentPolicy.cutoff(c)))).toList();
        var history = app == null ? List.<RankedRecruitment.Event>of() : jdbc.sql("""
                SELECT from_slot_id,to_slot_id,occurred_at FROM ranked_assignment_events
                WHERE application_id=:app ORDER BY id
                """).param("app", app.id).query((rs, row) -> new RankedRecruitment.Event(
                        rs.getObject(1, Long.class), rs.getObject(2, Long.class),
                        rs.getObject(3, LocalDateTime.class))).list();
        var offers = app == null ? List.<OfferView>of() : pending(course).stream()
                .filter(o -> o.app == app.id).map(o -> new OfferView(o.id, o.target, o.due)).toList();
        String payment = app == null ? null : jdbc.sql("SELECT state FROM ranked_payments WHERE application_id=:id")
                .param("id", app.id).query(String.class).optional().orElse(null);
        boolean canJoin = bands.stream().anyMatch(b -> "CONFIRMED".equals(b.state)
                && ConsentPolicy.canOffer(b.candidate, now()));
        List<Long> recommendations = app != null && app.receiveProposals ? bands.stream()
                .filter(b -> "CONFIRMED".equals(b.state) && ConsentPolicy.canOffer(b.candidate, now()))
                .filter(b -> b.occupied + b.reserved < b.candidate.capacity())
                .filter(b -> prefs.stream().noneMatch(p -> p.slot == b.candidate.id()))
                .map(b -> b.candidate.id()).toList() : List.of();
        return new View(recruitment.closes, recruitment.phase,
                "RECRUITING".equals(recruitment.phase) && now().isBefore(recruitment.closes),
                recruitment.limit, recruitment.method, bands,
                app == null ? null : new ApplicationView(app.slot, app.state, app.allowMove, app.receiveProposals),
                prefs.stream().filter(p -> !p.withdrawn).sorted(Comparator.comparingInt(Preference::rank))
                        .map(Preference::slot).toList(),
                prefs.stream().filter(p -> p.auto && !p.withdrawn).map(Preference::slot).toList(),
                prefs.stream().filter(Preference::withdrawn).map(Preference::slot).toList(),
                history, payment, true, offers, recommendations, canJoin);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void submit(long course, long user, Request request) {
        Recruitment current = lock(course);
        if (current.host == user) throw bad("본인 클래스에는 신청할 수 없습니다.");
        LocalDateTime now = now();
        boolean initial = "RECRUITING".equals(current.phase) && now.isBefore(current.closes);
        boolean late = !"RECRUITING".equals(current.phase) && !"CANCELLED".equals(current.phase);
        if (!initial && !late) throw conflict("신청 가능한 기간이 아닙니다.");
        Applicant previous = applicant(course, user);
        if (previous != null && (previous.slot != null || !pendingFor(previous.id).isEmpty())) {
            throw conflict("배정 또는 제안 처리 중에는 신청서를 바꿀 수 없습니다.");
        }
        List<Long> ids = request.slotIds;
        Set<Long> auto = new HashSet<>(request.autoConfirmSlotIds == null ? List.of() : request.autoConfirmSlotIds);
        var candidates = legacy.candidates(course);
        Set<Long> valid = candidates.stream().map(Candidate::id).collect(Collectors.toSet());
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size()
                || !valid.containsAll(ids) || !ids.containsAll(auto)) throw bad("후보와 자동 확정 동의를 확인하세요.");
        if (!request.mockPrepay) throw bad("신청에는 모의 선결제 동의가 필요합니다.");
        var states = states(course);
        if (late && candidates.stream().filter(c -> ids.contains(c.id())).anyMatch(c ->
                !"CONFIRMED".equals(states.get(c.id())) || !ConsentPolicy.canOffer(c, now))) {
            throw conflict("추가 신청은 충원 마감까지 1시간 이상 남은 개설 반만 가능합니다.");
        }
        if (previous != null && preferences(course).stream()
                .anyMatch(p -> p.app == previous.id && p.withdrawn && ids.contains(p.slot))) {
            throw conflict("거절하거나 만료된 후보는 다시 신청할 수 없습니다.");
        }
        jdbc.sql("""
                INSERT INTO ranked_applications(course_id,user_id,allow_move,receive_proposals,state)
                VALUES (:course,:user,:move,:receive,:state)
                ON DUPLICATE KEY UPDATE allow_move=:move,receive_proposals=:receive,state=:state
                """).param("course", course).param("user", user).param("move", request.allowMove)
                .param("receive", request.receiveProposals).param("state", initial ? "SUBMITTED" : "WAITING").update();
        long app = applicant(course, user).id;
        // Keep withdrawn choices as permanent rejection records.
        jdbc.sql("DELETE FROM ranked_preferences WHERE application_id=:app AND withdrawn=FALSE AND slot_id NOT IN (:ids)")
                .param("app", app).param("ids", ids).update();
        for (int i = 0; i < ids.size(); i++) {
            jdbc.sql("""
                    INSERT INTO ranked_preferences(application_id,slot_id,preference_rank,auto_confirm)
                    VALUES (:app,:slot,:rank,:auto)
                    ON DUPLICATE KEY UPDATE preference_rank=:rank,auto_confirm=:auto
                    """).param("app", app).param("slot", ids.get(i)).param("rank", i + 1)
                    .param("auto", auto.contains(ids.get(i))).update();
        }
        jdbc.sql("""
                INSERT INTO ranked_payments(application_id,amount,state) VALUES (:app,:amount,'HELD')
                ON DUPLICATE KEY UPDATE amount=:amount,state='HELD'
                """).param("app", app).param("amount", current.price).update();
        if (late) advance(course, current, now);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void settings(long course, long user, Settings request) {
        Recruitment current = lock(course);
        Applicant app = requiredApplicant(course, user);
        Set<Long> auto = new HashSet<>(request.autoConfirmSlotIds == null ? List.of() : request.autoConfirmSlotIds);
        var prefs = preferences(course).stream().filter(p -> p.app == app.id && !p.withdrawn).toList();
        if (!prefs.stream().map(Preference::slot).collect(Collectors.toSet()).containsAll(auto)) {
            throw bad("신청한 후보에만 동의할 수 있습니다.");
        }
        for (Preference p : prefs) jdbc.sql("""
                UPDATE ranked_preferences SET auto_confirm=:auto WHERE id=:id
                """).param("auto", auto.contains(p.slot)).param("id", p.receipt).update();
        jdbc.sql("UPDATE ranked_applications SET allow_move=:move,receive_proposals=:receive WHERE id=:id")
                .param("move", request.allowMove).param("receive", request.receiveProposals).param("id", app.id).update();
        // Pending proposals still require a response; changing settings never accepts an old proposal silently.
        if (!"RECRUITING".equals(current.phase)) advance(course, current, now());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void decide(long course, Long actor) {
        Recruitment preview = read(course);
        if (actor != null && preview.host != actor) throw bad("본인 클래스만 판정할 수 있습니다.");
        jdbc.sql("SELECT id FROM users WHERE id=:host FOR UPDATE").param("host", preview.host).query(Long.class).single();
        Recruitment current = lock(course);
        if (!"RECRUITING".equals(current.phase)) return;
        LocalDateTime now = now();
        if (now.isBefore(current.closes)) throw conflict("모집 마감 이후에 판정합니다.");
        var occupied = hostSessions(current.host, course);
        List<Candidate> available = legacy.candidates(course).stream()
                .filter(c -> ConsentPolicy.canOffer(c, now))
                .filter(c -> c.sessions().stream().noneMatch(s -> occupied.stream().anyMatch(s::overlaps))).toList();
        var prefs = eligiblePreferences(course);
        var choices = prefs.stream().map(Preference::choice).toList();
        var consented = prefs.stream().filter(Preference::auto).map(Preference::receipt).collect(Collectors.toSet());
        Plan committed = ConsentPolicy.committedPlan(available, choices, consented, current.limit, current.method);
        Set<Long> fixedPeople = committed.assigned().stream().map(Choice::application).collect(Collectors.toSet());
        List<Candidate> fixedBands = available.stream().filter(c -> committed.opened().contains(c.id())).toList();
        List<Candidate> extraBands = available.stream().filter(c -> !committed.opened().contains(c.id()))
                .filter(c -> fixedBands.stream().noneMatch(c::overlaps)).toList();
        Plan tentative = current.limit > fixedBands.size()
                ? RankedAllocator.select(extraBands, choices.stream().filter(c -> !fixedPeople.contains(c.application())).toList(),
                    current.limit - fixedBands.size(), current.method)
                : new Plan(List.of(), List.of(), java.math.BigInteger.ZERO);
        jdbc.sql("UPDATE ranked_recruitments SET phase='PROPOSING',decided_at=:now WHERE course_id=:id")
                .param("id", course).param("now", now).update();
        jdbc.sql("UPDATE course_slots SET status='CLOSED' WHERE course_id=:id").param("id", course).update();
        for (long slot : committed.opened()) setSlot(slot, "CONFIRMED");
        for (long slot : tentative.opened()) setSlot(slot, "AWAITING_HOST");
        jdbc.sql("UPDATE ranked_applications SET state='WAITING' WHERE course_id=:id AND state='SUBMITTED'")
                .param("id", course).update();
        Map<Long, Candidate> byId = available.stream().collect(Collectors.toMap(Candidate::id, c -> c));
        for (Choice choice : committed.assigned()) assign(choice.application(), byId.get(choice.slot()), null);
        for (Choice choice : tentative.assigned()) {
            Preference p = prefs.stream().filter(pref -> pref.receipt == choice.receipt()).findFirst().orElseThrow();
            if (p.auto) assign(p.app, byId.get(p.slot), null);
            else offer(p.app, null, byId.get(p.slot), now);
        }
        for (Candidate c : legacy.candidates(course)) {
            if (committed.opened().contains(c.id()) || tentative.opened().contains(c.id())) continue;
            String reason = !ConsentPolicy.canOffer(c, now) ? "OFFER_WINDOW_ELAPSED"
                    : c.sessions().stream().anyMatch(t -> occupied.stream().anyMatch(t::overlaps)) ? "HOST_CONFLICT"
                    : choices.stream().filter(p -> p.slot() == c.id()).map(Choice::application).distinct().count() < c.minimum()
                        ? "INSUFFICIENT_APPLICANTS" : "NOT_SELECTED";
            note(c.id(), reason, now);
        }
        advance(course, current, now);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void respond(long course, long user, Response response) {
        Recruitment current = lock(course);
        Applicant app = requiredApplicant(course, user);
        Offer offer = jdbc.sql("""
                SELECT id,application_id,source_slot_id,target_slot_id,expires_at FROM ranked_offers
                WHERE id=:id AND application_id=:app AND state='PENDING'
                """).param("id", response.offerId).param("app", app.id).query((rs,row) ->
                new Offer(rs.getLong(1), rs.getLong(2), rs.getObject(3, Long.class), rs.getLong(4),
                        rs.getObject(5, LocalDateTime.class))).optional().orElse(null);
        if (offer == null) throw conflict("이미 응답했거나 종료된 제안입니다.");
        LocalDateTime now = now();
        Candidate target = legacy.candidates(course).stream().filter(c -> c.id() == offer.target).findFirst().orElseThrow();
        if (!now.isBefore(offer.due) || !now.isBefore(ConsentPolicy.cutoff(target))) {
            finishOffer(offer, "EXPIRED", now);
            advance(course, current, now);
            return;
        }
        if (response.accept) {
            if (!Objects.equals(app.slot, offer.source)) throw conflict("기존 배정이 변경되어 제안을 수락할 수 없습니다.");
            if (!canLeave(app, counts(course), legacy.candidates(course), states(course))) {
                throw conflict("출발 반의 최소 인원을 보호하기 위해 이동할 수 없습니다.");
            }
            finishOffer(offer, "ACCEPTED", now);
            jdbc.sql("UPDATE ranked_preferences SET auto_confirm=TRUE WHERE application_id=:app AND slot_id=:slot")
                    .param("app", app.id).param("slot", target.id()).update();
            assign(app.id, target, app.slot);
        } else finishOffer(offer, "DECLINED", now);
        advance(course, current, now);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void cancel(long course, long user) {
        Recruitment current = lock(course);
        Applicant app = requiredApplicant(course, user);
        if ("CANCELLED".equals(app.state)) return;
        if (app.slot != null && legacy.candidates(course).stream().anyMatch(c ->
                c.id() == app.slot && !now().isBefore(c.sessions().getFirst().startsAt()))) {
            throw conflict("첫 수업 시작 후 온라인 취소는 지원하지 않습니다.");
        }
        for (Offer offer : pendingFor(app.id)) finishOffer(offer, "CANCELLED", now());
        jdbc.sql("UPDATE ranked_applications SET state='CANCELLED',assigned_slot_id=NULL WHERE id=:id")
                .param("id", app.id).update();
        refund(app.id);
        if (app.slot != null) event(app.id, app.slot, null);
        if (!"RECRUITING".equals(current.phase)) advance(course, current, now());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void sweep(long course) {
        Recruitment current = lock(course);
        if (!"RECRUITING".equals(current.phase) && !"CANCELLED".equals(current.phase)) advance(course, current, now());
    }

    private void advance(long course, Recruitment current, LocalDateTime now) {
        for (Offer pending : pending(course)) if (!now.isBefore(pending.due)) finishOffer(pending, "EXPIRED", now);
        var candidates = legacy.candidates(course);
        var states = states(course);
        // Only actual accepted seats count toward opening, never a pending offer.
        var counts = counts(course);
        for (Candidate candidate : candidates) {
            if (!"AWAITING_HOST".equals(states.get(candidate.id()))) continue;
            int accepted = counts.getOrDefault(candidate.id(), 0);
            if (accepted >= candidate.minimum()) setSlot(candidate.id(), "CONFIRMED");
            else {
                Set<Long> assigned = applicants(course).stream().filter(a -> a.slot != null)
                        .map(Applicant::id).collect(Collectors.toSet());
                long potential = eligiblePreferences(course).stream()
                        .filter(p -> p.slot == candidate.id() && !assigned.contains(p.app))
                        .map(Preference::app).distinct().count();
                if (!now.isBefore(ConsentPolicy.cutoff(candidate)) || accepted + potential < candidate.minimum()) {
                    closeTentative(course, candidate, now);
                }
            }
        }
        selectFallback(course, current, candidates, now);
        fill(course, candidates, now);
        // Auto confirmations during fill may have met a tentative minimum.
        states = states(course);
        counts = counts(course);
        for (Candidate candidate : candidates) {
            if ("AWAITING_HOST".equals(states.get(candidate.id())) && counts.getOrDefault(candidate.id(), 0) >= candidate.minimum()) {
                setSlot(candidate.id(), "CONFIRMED");
            }
        }
        states = states(course);
        boolean proposing = states.containsValue("AWAITING_HOST");
        boolean confirmed = states.containsValue("CONFIRMED");
        String phase = proposing ? "PROPOSING" : confirmed ? "CONFIRMED" : "CANCELLED";
        jdbc.sql("UPDATE ranked_recruitments SET phase=:phase,finalized_at=CASE WHEN :pending THEN NULL ELSE COALESCE(finalized_at,:now) END WHERE course_id=:id")
                .param("phase", phase).param("pending", proposing).param("now", now).param("id", course).update();
        jdbc.sql("UPDATE courses SET status=:state WHERE id=:id")
                .param("state", confirmed ? "CONFIRMED" : proposing ? "RECRUITING" : "CANCELLED").param("id", course).update();
        updateApplications(course, candidates, states, now);
        jdbc.sql("""
                UPDATE course_slots s SET active_count=(SELECT COUNT(*) FROM ranked_applications a WHERE a.assigned_slot_id=s.id)
                WHERE s.course_id=:id
                """).param("id", course).update();
    }

    private void fill(long course, List<Candidate> candidates, LocalDateTime now) {
        var states = states(course);
        var prefs = eligiblePreferences(course);
        Map<Long, Applicant> apps = applicants(course).stream().collect(Collectors.toMap(Applicant::id, a -> a));
        var counts = counts(course);
        var pending = pending(course);
        Set<Long> reservedPeople = pending.stream().map(Offer::app).collect(Collectors.toSet());
        Map<Long, Long> reserved = pending.stream().collect(Collectors.groupingBy(Offer::target, Collectors.counting()));
        // Revisit earlier slots after an upward move releases a seat. Every move strictly improves rank.
        boolean moved;
        do {
            moved = false;
            for (Candidate candidate : candidates) {
                if (!Set.of("CONFIRMED", "AWAITING_HOST").contains(states.get(candidate.id()))
                        || !ConsentPolicy.canOffer(candidate, now)) continue;
                while (counts.getOrDefault(candidate.id(), 0) + reserved.getOrDefault(candidate.id(), 0L) < candidate.capacity()) {
                    Applicant selected = null;
                    Preference chosen = null;
                    for (Preference p : prefs) {
                        Applicant a = apps.get(p.app);
                        if (p.slot != candidate.id() || a == null || reservedPeople.contains(a.id)
                                || Objects.equals(a.slot, candidate.id())) continue;
                        Integer rank = prefs.stream().filter(other -> other.app == a.id && Objects.equals(a.slot, other.slot))
                                .map(Preference::rank).findFirst().orElse(null);
                        if (a.slot != null && (!a.allowMove || !ConsentPolicy.higher(rank, p.rank)
                                || !canLeave(a, counts, candidates, states))) continue;
                        // Existing seats only move to a fully opened class, never to a tentative one.
                        if (a.slot != null && !"CONFIRMED".equals(states.get(candidate.id()))) continue;
                        selected = a;
                        chosen = p;
                        break;
                    }
                    if (selected == null) break;
                    if (chosen.auto) {
                        assign(selected.id, candidate, selected.slot);
                        if (selected.slot != null) counts.merge(selected.slot, -1, Integer::sum);
                        counts.merge(candidate.id(), 1, Integer::sum);
                        apps.put(selected.id, new Applicant(selected.id, candidate.id(), "REGISTERED",
                                selected.allowMove, selected.receiveProposals));
                        moved = true;
                    } else {
                        offer(selected.id, selected.slot, candidate, now);
                        reservedPeople.add(selected.id);
                        reserved.merge(candidate.id(), 1L, Long::sum);
                    }
                }
            }
        } while (moved);
    }

    private boolean canLeave(Applicant app, Map<Long, Integer> counts, List<Candidate> candidates, Map<Long, String> states) {
        if (app.slot == null) return true;
        Candidate source = candidates.stream().filter(c -> c.id() == app.slot).findFirst().orElseThrow();
        return "CONFIRMED".equals(states.get(app.slot)) && now().isBefore(ConsentPolicy.cutoff(source))
                && counts.getOrDefault(app.slot, 0) > source.minimum();
    }

    private void updateApplications(long course, List<Candidate> candidates, Map<Long, String> states, LocalDateTime now) {
        boolean provisional = states.containsValue("AWAITING_HOST");
        Set<Long> possible = candidates.stream().filter(c ->
                (Set.of("CONFIRMED", "AWAITING_HOST").contains(states.get(c.id()))
                    || provisional && "CLOSED".equals(states.get(c.id())))
                && now.isBefore(ConsentPolicy.cutoff(c))).map(Candidate::id).collect(Collectors.toSet());
        Set<Long> pendingApps = pending(course).stream().map(Offer::app).collect(Collectors.toSet());
        var allPreferences = preferences(course);
        for (Applicant app : applicants(course)) {
            if (app.slot != null || "CANCELLED".equals(app.state)) continue;
            boolean waiting = allPreferences.stream().anyMatch(p -> p.app == app.id && !p.withdrawn && possible.contains(p.slot));
            String state = pendingApps.contains(app.id) ? "OFFER_PENDING" : waiting ? "WAITING" : "UNPLACED";
            jdbc.sql("UPDATE ranked_applications SET state=:state WHERE id=:id").param("state", state).param("id", app.id).update();
            if ("UNPLACED".equals(state)) refund(app.id);
        }
    }

    private void closeTentative(long course, Candidate candidate, LocalDateTime now) {
        for (Offer offer : pending(course)) if (offer.target == candidate.id()) finishOffer(offer, "CANCELLED", now);
        for (Applicant app : applicants(course)) if (Objects.equals(app.slot, candidate.id())) {
            jdbc.sql("UPDATE ranked_applications SET assigned_slot_id=NULL,state='WAITING' WHERE id=:id").param("id", app.id).update();
            jdbc.sql("UPDATE ranked_payments SET state='HELD' WHERE application_id=:id").param("id", app.id).update();
            event(app.id, app.slot, null);
        }
        setSlot(candidate.id(), "CANCELLED");
        note(candidate.id(), "MINIMUM_NOT_MET", now);
    }

    private void selectFallback(long course, Recruitment current, List<Candidate> candidates, LocalDateTime now) {
        var states = states(course);
        var selected = candidates.stream().filter(c ->
                Set.of("CONFIRMED", "AWAITING_HOST").contains(states.get(c.id()))).toList();
        int remaining = current.limit - selected.size();
        if (remaining <= 0) return;
        var occupied = hostSessions(current.host, course);
        var options = candidates.stream().filter(c -> "CLOSED".equals(states.get(c.id())))
                .filter(c -> ConsentPolicy.canOffer(c, now))
                .filter(c -> selected.stream().noneMatch(c::overlaps))
                .filter(c -> c.sessions().stream().noneMatch(s -> occupied.stream().anyMatch(s::overlaps))).toList();
        Set<Long> unavailable = applicants(course).stream().filter(a -> a.slot != null)
                .map(Applicant::id).collect(Collectors.toSet());
        pending(course).forEach(o -> unavailable.add(o.app));
        var prefs = eligiblePreferences(course).stream().filter(p -> !unavailable.contains(p.app)).toList();
        Plan plan = RankedAllocator.select(options, prefs.stream().map(Preference::choice).toList(), remaining, current.method);
        for (long slot : plan.opened()) setSlot(slot, "AWAITING_HOST");
        var byId = options.stream().collect(Collectors.toMap(Candidate::id, c -> c));
        for (Choice choice : plan.assigned()) {
            Preference p = prefs.stream().filter(pref -> pref.receipt == choice.receipt()).findFirst().orElseThrow();
            if (p.auto) assign(p.app, byId.get(p.slot), null);
            else offer(p.app, null, byId.get(p.slot), now);
        }
    }

    private void assign(long app, Candidate candidate, Long source) {
        String state = jdbc.sql("SELECT status FROM course_slots WHERE id=:id")
                .param("id", candidate.id()).query(String.class).single();
        jdbc.sql("UPDATE ranked_applications SET assigned_slot_id=:slot,state=:state,payment_due_at=NULL WHERE id=:id")
                .param("slot", candidate.id()).param("state", "CONFIRMED".equals(state) ? "REGISTERED" : "CONDITIONAL")
                .param("id", app).update();
        jdbc.sql("UPDATE ranked_payments SET state='ALLOCATED' WHERE application_id=:id AND state IN ('HELD','ALLOCATED')")
                .param("id", app).update();
        event(app, source, candidate.id());
    }

    private void offer(long app, Long source, Candidate candidate, LocalDateTime now) {
        jdbc.sql("""
                INSERT INTO ranked_offers(application_id,source_slot_id,target_slot_id,expires_at,created_at)
                VALUES (:app,:source,:target,:due,:now)
                """).param("app", app).param("source", source, Types.BIGINT).param("target", candidate.id())
                .param("due", now.plusHours(1)).param("now",now).update();
    }

    private void finishOffer(Offer offer, String state, LocalDateTime now) {
        jdbc.sql("UPDATE ranked_offers SET state=:state,responded_at=:now WHERE id=:id AND state='PENDING'")
                .param("state", state).param("now", now).param("id", offer.id).update();
        if (Set.of("DECLINED", "EXPIRED").contains(state)) jdbc.sql("""
                UPDATE ranked_preferences SET withdrawn=TRUE,auto_confirm=FALSE WHERE application_id=:app AND slot_id=:slot
                """).param("app", offer.app).param("slot", offer.target).update();
    }

    private void event(long app, Long from, Long to) {
        jdbc.sql("INSERT INTO ranked_assignment_events(application_id,from_slot_id,to_slot_id,occurred_at) VALUES (:app,:from,:to,:at)")
                .param("app", app).param("from", from, Types.BIGINT).param("to", to, Types.BIGINT).param("at",now()).update();
    }

    private void setSlot(long slot, String state) {
        if ("CONFIRMED".equals(state)) jdbc.sql("""
                UPDATE ranked_applications SET state='REGISTERED' WHERE assigned_slot_id=:slot AND state='CONDITIONAL'
                """).param("slot", slot).update();
        jdbc.sql("UPDATE course_slots SET status=:state WHERE id=:id").param("state", state).param("id", slot).update();
    }

    private Map<Long, Integer> counts(long course) {
        return jdbc.sql("""
                SELECT assigned_slot_id,COUNT(*) AS n FROM ranked_applications
                WHERE course_id=:course AND assigned_slot_id IS NOT NULL GROUP BY assigned_slot_id
                """).param("course", course).query((rs,row) -> Map.entry(rs.getLong(1), rs.getInt(2))).list()
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Map<Long, String> states(long course) {
        return jdbc.sql("SELECT id,status FROM course_slots WHERE course_id=:id").param("id", course)
                .query((rs,row) -> Map.entry(rs.getLong(1), rs.getString(2))).list()
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private List<Applicant> applicants(long course) {
        return jdbc.sql("SELECT id,assigned_slot_id,state,allow_move,receive_proposals FROM ranked_applications WHERE course_id=:course")
                .param("course", course).query((rs,row) -> new Applicant(rs.getLong(1), rs.getObject(2, Long.class),
                        rs.getString(3), rs.getBoolean(4), rs.getBoolean(5))).list();
    }

    private Applicant applicant(long course, long user) {
        return jdbc.sql("SELECT id,assigned_slot_id,state,allow_move,receive_proposals FROM ranked_applications WHERE course_id=:course AND user_id=:user")
                .param("course", course).param("user", user).query((rs,row) -> new Applicant(rs.getLong(1), rs.getObject(2, Long.class),
                        rs.getString(3), rs.getBoolean(4), rs.getBoolean(5))).optional().orElse(null);
    }

    private Applicant requiredApplicant(long course, long user) {
        Applicant app = applicant(course, user);
        if (app == null) throw bad("신청 내역이 없습니다.");
        return app;
    }

    private List<Preference> preferences(long course) {
        return jdbc.sql("""
                SELECT p.id,p.application_id,p.slot_id,p.preference_rank,p.auto_confirm,p.withdrawn
                FROM ranked_preferences p JOIN ranked_applications a ON a.id=p.application_id
                WHERE a.course_id=:course ORDER BY p.id
                """).param("course", course).query((rs,row) -> new Preference(rs.getLong(1), rs.getLong(2),
                        rs.getLong(3), rs.getInt(4), rs.getBoolean(5), rs.getBoolean(6))).list();
    }

    private List<Preference> eligiblePreferences(long course) {
        Set<Long> paid = jdbc.sql("""
                SELECT a.id FROM ranked_applications a JOIN ranked_payments p ON p.application_id=a.id
                WHERE a.course_id=:course AND a.state NOT IN ('CANCELLED','PAYMENT_FAILED')
                AND p.state IN ('HELD','ALLOCATED')
                """).param("course", course).query(Long.class).list().stream().collect(Collectors.toSet());
        return preferences(course).stream().filter(p -> !p.withdrawn && paid.contains(p.app)).toList();
    }

    private List<Offer> pending(long course) {
        return jdbc.sql("""
                SELECT o.id,o.application_id,o.source_slot_id,o.target_slot_id,o.expires_at FROM ranked_offers o
                JOIN ranked_applications a ON a.id=o.application_id WHERE a.course_id=:course AND o.state='PENDING' ORDER BY o.id
                """).param("course", course).query((rs,row) -> new Offer(rs.getLong(1), rs.getLong(2),
                        rs.getObject(3, Long.class), rs.getLong(4), rs.getObject(5, LocalDateTime.class))).list();
    }

    private List<Offer> pendingFor(long app) {
        return jdbc.sql("SELECT id,application_id,source_slot_id,target_slot_id,expires_at FROM ranked_offers WHERE application_id=:app AND state='PENDING'")
                .param("app", app).query((rs,row) -> new Offer(rs.getLong(1), rs.getLong(2),
                        rs.getObject(3, Long.class), rs.getLong(4), rs.getObject(5, LocalDateTime.class))).list();
    }

    private Recruitment read(long course) {
        return jdbc.sql("""
                SELECT c.host_id,c.price,r.phase,r.closes_at,r.max_open,r.method FROM courses c
                JOIN ranked_recruitments r ON r.course_id=c.id WHERE c.id=:id AND r.flow_version=2
                """).param("id", course).query((rs,row) -> new Recruitment(rs.getLong(1), rs.getInt(2),
                        rs.getString(3), rs.getObject(4, LocalDateTime.class), rs.getInt(5), Method.valueOf(rs.getString(6))))
                .optional().orElseThrow(() -> bad("새 방식 모집을 찾을 수 없습니다."));
    }

    private Recruitment lock(long course) {
        Recruitment preview = read(course);
        jdbc.sql("SELECT id FROM users WHERE id=:host FOR UPDATE")
                .param("host", preview.host).query(Long.class).single();
        jdbc.sql("SELECT course_id FROM ranked_recruitments WHERE course_id=:id FOR UPDATE")
                .param("id", course).query(Long.class).single();
        return read(course);
    }

    record ScheduleWarning(int candidateIndex, String label, String code) {}

    @Transactional(readOnly = true)
    public List<ScheduleWarning> scheduleWarnings(long host, RankedRecruitment.Draft draft) {
        boolean allowed = jdbc.sql("SELECT EXISTS(SELECT 1 FROM users WHERE id=:id AND role='HOST')")
                .param("id",host).query(Boolean.class).single();
        if (!allowed) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
        if (draft == null || draft.candidates() == null || draft.candidates().size() > 5) throw bad("수업 후보를 확인하세요.");
        var occupied = hostSessions(host, -1);
        List<ScheduleWarning> warnings = new ArrayList<>();
        for (int i=0; i<draft.candidates().size(); i++) {
            var c = draft.candidates().get(i);
            if (c == null || c.sessions() == null || c.sessions().size()>100) throw bad("회차를 확인하세요.");
            for (var t : c.sessions()) if(t==null || t.startsAt()==null || t.endsAt()==null || !t.endsAt().isAfter(t.startsAt()))
                throw bad("회차 시작·종료를 확인하세요.");
            if (c.sessions().stream().anyMatch(t -> occupied.stream().anyMatch(t::overlaps)))
                warnings.add(new ScheduleWarning(i, c.label(), "HOST_CONFLICT"));
        }
        return warnings;
    }

    private void note(long slot, String reason, LocalDateTime at) {
        jdbc.sql("INSERT INTO ranked_decision_notes(slot_id,reason,decided_at) VALUES(:slot,:reason,:at) ON DUPLICATE KEY UPDATE reason=:reason,decided_at=:at")
            .param("slot",slot).param("reason",reason).param("at",at).update();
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
    private void refund(long app) {
        if (payments != null) payments.refund(app);
        else jdbc.sql("UPDATE ranked_payments SET state='REFUNDED' WHERE application_id=:id AND state IN ('HELD','ALLOCATED')").param("id",app).update();
    }

}
