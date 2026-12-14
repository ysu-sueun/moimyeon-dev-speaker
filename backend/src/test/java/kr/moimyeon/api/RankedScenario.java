package kr.moimyeon.api;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

import static kr.moimyeon.api.RankedAllocator.*;

class RankedScenario {
    private record Submission(long person, LocalDateTime receivedAt, List<Candidate> preferences) {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: RankedScenario <scenario.txt>");
        var bands = new LinkedHashMap<String, Candidate>();
        var people = new LinkedHashMap<Long, String>();
        var submissions = new ArrayList<Submission>();
        var expected = new EnumMap<Method, List<String>>(Method.class);
        var methods = EnumSet.allOf(Method.class);
        int limit = 1;
        int lineNumber = 0;
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            lineNumber++;
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            String[] fields = line.strip().split("\\s+");
            try {
                switch (fields[0]) {
                    case "limit" -> {
                        if (fields.length != 2) throw new IllegalArgumentException("Expected: limit 1");
                        limit = Integer.parseInt(fields[1]);
                    }
                    case "method" -> {
                        if (fields.length != 2) throw new IllegalArgumentException("Expected: method BOTH, POINTS or LEXICOGRAPHIC");
                        methods = fields[1].equals("BOTH") ? EnumSet.allOf(Method.class) : EnumSet.of(Method.valueOf(fields[1]));
                    }
                    case "expect" -> {
                        if (fields.length < 3 || expected.putIfAbsent(Method.valueOf(fields[1]),
                                List.of(fields).subList(2, fields.length)) != null) {
                            throw new IllegalArgumentException("Expected: expect METHOD opened=BAND student=BAND:rank");
                        }
                    }
                    case "band", "weekly" -> {
                        boolean weekly = fields[0].equals("weekly");
                        if ((weekly ? fields.length != 9 : fields.length < 6 || (fields.length - 4) % 2 != 0)
                                || bands.containsKey(fields[1])) {
                            throw new IllegalArgumentException("Expected unique band name, min, capacity and schedule");
                        }
                        int min = Integer.parseInt(fields[2]);
                        int capacity = Integer.parseInt(fields[3]);
                        if (min < 1 || capacity < min || capacity > 50 || bands.size() == 5) {
                            throw new IllegalArgumentException("Use 1–50 seats and up to 5 bands");
                        }
                        List<Session> sessions = weekly ? weeklySessions(fields) : explicitSessions(fields);
                        bands.put(fields[1], new Candidate(bands.size() + 1L, fields[1], min, capacity, sessions));
                    }
                    case "apply", "apply-at" -> {
                        boolean timed = fields[0].equals("apply-at");
                        int firstPreference = timed ? 3 : 2;
                        if (fields.length <= firstPreference || people.containsValue(fields[1])) {
                            throw new IllegalArgumentException("Expected unique student name and at least one preference");
                        }
                        long person = people.size() + 1L;
                        people.put(person, fields[1]);
                        var seen = new HashSet<String>();
                        var preferences = new ArrayList<Candidate>();
                        for (int i = firstPreference; i < fields.length; i++) {
                            Candidate band = bands.get(fields[i]);
                            if (band == null || !seen.add(fields[i])) throw new IllegalArgumentException("Unknown or duplicate band: " + fields[i]);
                            preferences.add(band);
                        }
                        submissions.add(new Submission(person, timed ? LocalDateTime.parse(fields[2]) : null, preferences));
                    }
                    default -> throw new IllegalArgumentException("Unknown command: " + fields[0]);
                }
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("Line " + lineNumber + ": " + invalid.getMessage(), invalid);
            }
        }
        if (limit < 1 || limit > bands.size()) throw new IllegalArgumentException("limit must be between 1 and the number of bands");
        var candidates = List.copyOf(bands.values());
        if (submissions.stream().anyMatch(s -> s.receivedAt() != null)) {
            if (submissions.stream().anyMatch(s -> s.receivedAt() == null)) {
                throw new IllegalArgumentException("Use either apply or apply-at for all students in a scenario");
            }
            // Stable sort preserves input order for identical timestamps.
            submissions.sort(Comparator.comparing(Submission::receivedAt));
        }
        var choices = new ArrayList<Choice>();
        for (Submission submission : submissions) {
            for (int i = 0; i < submission.preferences().size(); i++) {
                choices.add(new Choice(choices.size() + 1L, submission.person(),
                        submission.preferences().get(i).id(), i + 1));
            }
        }
        if (!methods.containsAll(expected.keySet())) throw new IllegalArgumentException("An expected method is disabled");
        for (Candidate band : candidates) {
            Session first = band.sessions().getFirst();
            Session last = band.sessions().getLast();
            System.out.printf("%s: %d sessions, %s to %s%n",
                    band.label(), band.sessions().size(), first.startsAt(), last.endsAt());
        }
        for (Method method : methods) {
            Plan plan = select(candidates, choices, limit, method);
            System.out.println("\n" + method + " | assigned: " + plan.assigned().size());
            var opened = plan.opened().stream().map(id -> candidates.get(id.intValue() - 1).label()).toList();
            System.out.println("Opened: " + opened);
            var actual = new ArrayList<String>();
            actual.add("opened=" + (opened.isEmpty() ? "-" : String.join(",", opened)));
            var assignments = new HashMap<Long, Choice>();
            plan.assigned().forEach(choice -> assignments.put(choice.application(), choice));
            people.forEach((id, name) -> {
                Choice choice = assignments.get(id);
                String result = choice == null
                        ? choices.stream().anyMatch(pref -> pref.application() == id && plan.opened().contains(pref.slot()))
                            ? "WAITING" : "UNPLACED"
                        : candidates.get((int) choice.slot() - 1).label() + ":" + choice.rank();
                System.out.println(name + " -> " + result);
                actual.add(name + "=" + result);
            });
            if (expected.containsKey(method)) {
                if (!new HashSet<>(actual).equals(new HashSet<>(expected.get(method)))) {
                    throw new AssertionError(method + " expected " + expected.get(method) + ", got " + actual);
                }
                System.out.println("PASS " + method);
            }
        }
    }

    private static List<Session> explicitSessions(String[] fields) {
        var sessions = new ArrayList<Session>();
        for (int i = 4; i < fields.length; i += 2) {
            var session = new Session(LocalDateTime.parse(fields[i]), LocalDateTime.parse(fields[i + 1]));
            if (!session.startsAt().isBefore(session.endsAt()) || sessions.stream().anyMatch(session::overlaps)) {
                throw new IllegalArgumentException("Session times must be ordered and cannot overlap in a band");
            }
            sessions.add(session);
        }
        sessions.sort(Comparator.comparing(Session::startsAt));
        return sessions;
    }

    private static List<Session> weeklySessions(String[] fields) {
        LocalDate monday = LocalDate.parse(fields[4]);
        int weeks = Integer.parseInt(fields[5]);
        var days = EnumSet.noneOf(DayOfWeek.class);
        for (String value : fields[6].split(",", -1)) {
            if (!days.add(DayOfWeek.valueOf(value))) throw new IllegalArgumentException("Duplicate weekday: " + value);
        }
        LocalTime start = LocalTime.parse(fields[7]);
        LocalTime end = LocalTime.parse(fields[8]);
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY || weeks < 1 || weeks > 100
                || weeks * days.size() > 100 || !start.isBefore(end)) {
            throw new IllegalArgumentException("Use a Monday anchor, 1–100 sessions and a same-day start before end");
        }
        var sessions = new ArrayList<Session>();
        for (int week = 0; week < weeks; week++) {
            for (DayOfWeek day : days) {
                LocalDate date = monday.plusWeeks(week).plusDays(day.getValue() - 1);
                sessions.add(new Session(date.atTime(start), date.atTime(end)));
            }
        }
        return sessions;
    }
}
