package kr.moimyeon.api;

import java.time.*;
import java.util.*;

/**
 * 강사 일정 계산 (결정 003·004·005). DB 를 모르는 순수 계산이라 검색·상세 달력·요청 검사·수락 검사가 모두 같은 답을 낸다.
 * <pre>
 * 가능한 시간 = 요일 규칙(겹치거나 맞닿은 구간은 합침)
 *            − (확정 강의 ± 이동 여유) − (외부 강의 ± 이동 여유) − 개인 일정
 * </pre>
 * 날짜 범위: 오늘 + 최소 사전 일수 ≤ 날짜 ≤ 오늘 + 공개 기간 − 1. 구간은 모두 반열린 [시작, 끝).
 */
final class InstructorSchedule {
    enum BusyKind {
        BOOKING(true), EXTERNAL_LECTURE(true), PERSONAL(false);
        final boolean travelBuffered;
        BusyKind(boolean travelBuffered) { this.travelBuffered = travelBuffered; }
    }

    /** 섭외자에게 알려 주는 사유 넷 (결정 009 D8). 강의인지 개인 일정인지는 구분하지 않는다. */
    enum Reason {
        LEAD_TIME("사전 일수 부족"), OUTSIDE_HOURS("가능 시간 밖"), OTHER_SCHEDULE("다른 일정 있음"), TRAVEL_BUFFER("이동 여유 시간에 걸림");
        final String label;
        Reason(String label) { this.label = label; }
    }

    /** 요일별 가능 시간. weekday 1=월 … 7=일. 자정을 넘는 구간은 없다(결정 003). */
    record Rule(int weekday, LocalTime start, LocalTime end) {
        Rule {
            if (weekday < 1 || weekday > 7) throw new IllegalArgumentException("weekday must be 1..7");
            Objects.requireNonNull(start); Objects.requireNonNull(end);
            if (!end.isAfter(start)) throw new IllegalArgumentException("rule end must be after start");
        }
    }

    record Busy(BusyKind kind, TimeRange range) {}

    private final Map<Integer, List<Rule>> rules;
    private final List<Busy> busy;
    private final Duration buffer;
    private final LocalDate firstBookable;
    private final LocalDate lastVisible;

    InstructorSchedule(List<Rule> rules, List<Busy> busy, Duration buffer, LocalDate firstBookable, LocalDate lastVisible) {
        var byDay = new HashMap<Integer, List<Rule>>();
        for (Rule r : merge(rules)) byDay.computeIfAbsent(r.weekday(), k -> new ArrayList<>()).add(r);
        this.rules = byDay;
        this.busy = List.copyOf(busy);
        this.buffer = buffer;
        this.firstBookable = firstBookable;
        this.lastVisible = lastVisible;
    }

    static InstructorSchedule of(List<Rule> rules, List<Busy> busy, BookingPolicy policy, LocalDate today) {
        return new InstructorSchedule(rules, busy, policy.travelBuffer(),
                today.plusDays(policy.minLeadDays()), today.plusDays(policy.visibleDays() - 1L));
    }

    LocalDate firstBookable() { return firstBookable; }
    LocalDate lastVisible() { return lastVisible; }

    /** 겹치거나 맞닿은 같은 요일 구간을 하나로 합친다. 계산용(저장 전 검증은 {@link #overlapping}). */
    static List<Rule> merge(List<Rule> input) {
        var sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingInt(Rule::weekday).thenComparing(Rule::start));
        var out = new ArrayList<Rule>();
        for (Rule r : sorted) {
            Rule last = out.isEmpty() ? null : out.getLast();
            if (last != null && last.weekday() == r.weekday() && !r.start().isAfter(last.end())) {
                out.set(out.size() - 1, new Rule(r.weekday(), last.start(), r.end().isAfter(last.end()) ? r.end() : last.end()));
            } else out.add(r);
        }
        return List.copyOf(out);
    }

    /** 같은 요일에서 실제로 겹치는(맞닿음 제외) 첫 두 구간. 없으면 빈 값. */
    static Optional<List<Rule>> overlapping(List<Rule> input) {
        var sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparingInt(Rule::weekday).thenComparing(Rule::start));
        for (int i = 1; i < sorted.size(); i++) {
            Rule a = sorted.get(i - 1), b = sorted.get(i);
            if (a.weekday() == b.weekday() && b.start().isBefore(a.end())) return Optional.of(List.of(a, b));
        }
        return Optional.empty();
    }

    /** 그 날짜의 요일 규칙 구간(합친 뒤). 사전 일수·공개 기간과 무관하다. */
    List<TimeRange> ruleWindows(LocalDate date) {
        return rules.getOrDefault(date.getDayOfWeek().getValue(), List.of()).stream()
                .map(r -> new TimeRange(date.atTime(r.start()), date.atTime(r.end()))).toList();
    }

    /** 일정이 실제로 막는 구간: 확정 강의·외부 강의는 앞뒤 이동 여유를 붙인다. */
    TimeRange blocking(Busy b) {
        return b.kind().travelBuffered ? b.range().widen(buffer) : b.range();
    }

    /** 규칙 − 막힌 구간. 강사 본인 달력용이라 사전 일수·공개 기간은 보지 않는다. */
    List<TimeRange> openWindows(LocalDate date) {
        return subtract(ruleWindows(date), busy.stream().map(this::blocking).toList());
    }

    /** 섭외자가 고를 수 있는 구간. 사전 일수 전이거나 공개 기간 뒤면 비어 있다. */
    List<TimeRange> bookableWindows(LocalDate date) {
        return bookableDate(date) ? openWindows(date) : List.of();
    }

    boolean bookableDate(LocalDate date) {
        return !date.isBefore(firstBookable) && !date.isAfter(lastVisible);
    }

    /**
     * 요청한 구간을 받을 수 있는지. 비어 있으면 가능.
     * 비어 있는 경우와 "bookableWindows 중 하나가 구간을 포함"하는 경우는 항상 같다(테스트로 확인).
     */
    Optional<Reason> check(TimeRange wanted) { return check(wanted, true); }

    /**
     * 수락할 때와 강사 요청함의 "지금 가능" 표시용. 사전 일수는 요청을 만들 때의 규칙이라 보지 않는다(결정 015 A).
     * 응답 기한이 가장 이른 희망 일정 시작보다 늦지 않으므로(결정 005), 기한 안의 요청이면 희망 일정은 아직 지나지 않았다.
     */
    Optional<Reason> checkIgnoringLeadTime(TimeRange wanted) { return check(wanted, false); }

    private Optional<Reason> check(TimeRange wanted, boolean leadTime) {
        LocalDate date = wanted.start().toLocalDate();
        if (leadTime && date.isBefore(firstBookable)) return Optional.of(Reason.LEAD_TIME);
        if (date.isAfter(lastVisible) || wanted.end().isAfter(date.plusDays(1).atStartOfDay())) return Optional.of(Reason.OUTSIDE_HOURS);
        if (ruleWindows(date).stream().noneMatch(w -> w.contains(wanted))) return Optional.of(Reason.OUTSIDE_HOURS);
        if (busy.stream().anyMatch(b -> b.range().overlaps(wanted))) return Optional.of(Reason.OTHER_SCHEDULE);
        if (busy.stream().anyMatch(b -> blocking(b).overlaps(wanted))) return Optional.of(Reason.TRAVEL_BUFFER);
        return Optional.empty();
    }

    /** base 의 각 구간에서 cuts 와 겹치는 부분을 뺀다. 결과는 시간 순, 길이 0 인 구간은 없다. */
    static List<TimeRange> subtract(List<TimeRange> base, List<TimeRange> cuts) {
        var sortedCuts = new ArrayList<>(cuts);
        sortedCuts.sort(Comparator.comparing(TimeRange::start));
        var out = new ArrayList<TimeRange>();
        for (TimeRange window : base) {
            LocalDateTime cursor = window.start();
            for (TimeRange cut : sortedCuts) {
                if (!cut.overlaps(window)) continue;
                if (cut.start().isAfter(cursor)) out.add(new TimeRange(cursor, cut.start()));
                if (cut.end().isAfter(cursor)) cursor = cut.end();
                if (!cursor.isBefore(window.end())) break;
            }
            if (cursor.isBefore(window.end())) out.add(new TimeRange(cursor, window.end()));
        }
        out.sort(Comparator.comparing(TimeRange::start));
        return List.copyOf(out);
    }
}
