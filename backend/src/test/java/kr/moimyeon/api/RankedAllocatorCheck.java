package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.util.*;
import static kr.moimyeon.api.RankedAllocator.*;

class RankedAllocatorCheck {
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 1, 10, 0);

    public static void main(String[] args) {
        checkMethods();
        checkJointOpening();
        checkRefill();
        compareWithExhaustiveSearch();
        System.out.println("Ranked allocation passed: both policies, limits, overlap, receipt ties, chained refill and 400 exhaustive comparisons.");
    }

    private static Candidate band(long id, int minimum, int capacity, int startHour) {
        return new Candidate(id, "Band " + id, minimum, capacity,
                List.of(new Session(START.plusHours(startHour), START.plusHours(startHour + 1))));
    }

    private static void checkMethods() {
        var bands = List.of(band(1, 2, 2, 0), band(2, 2, 2, 1));
        // A has rank 1+4, B rank 2+2. Slots 3 and 4 are unavailable.
        var choices = List.of(new Choice(1, 1, 1, 1), new Choice(2, 1, 2, 2),
                new Choice(3, 2, 3, 1), new Choice(4, 2, 2, 2),
                new Choice(5, 2, 4, 3), new Choice(6, 2, 1, 4));
        require(select(bands, choices, 1, Method.LEXICOGRAPHIC).opened().equals(List.of(1L)), "lexicographic");
        require(select(bands, choices, 1, Method.POINTS).opened().equals(List.of(2L)), "points");
        var tied = List.of(new Choice(2, 1, 1, 1), new Choice(1, 2, 1, 1));
        require(select(List.of(band(1, 1, 1, 0)), tied, 1, Method.POINTS)
                .assigned().getFirst().application() == 2, "receipt order");
    }

    private static void checkJointOpening() {
        var bands = List.of(band(1, 2, 2, 0), band(2, 2, 2, 1));
        var choices = new ArrayList<>(List.of(new Choice(1, 1, 1, 1), new Choice(2, 2, 1, 1),
                new Choice(3, 2, 2, 2), new Choice(4, 3, 2, 1)));
        require(select(bands, choices, 2, Method.POINTS).assigned().size() == 2, "shared applicant");
        choices.add(new Choice(5, 4, 2, 1));
        require(select(bands, choices, 2, Method.POINTS).assigned().size() == 4, "two openings");
        require(select(List.of(bands.getFirst(), band(2, 2, 2, 0)), choices, 2, Method.POINTS)
                .assigned().size() == 2, "conflict");
    }

    private static void checkRefill() {
        var choices = List.of(new Choice(1, 1, 2, 1), new Choice(2, 1, 1, 2),
                new Choice(3, 2, 1, 1), new Choice(4, 2, 2, 2),
                new Choice(5, 3, 2, 1), new Choice(6, 3, 3, 2), new Choice(7, 4, 3, 1),
                new Choice(8, 5, 1, 1));
        var seats = Map.of(1L, new Seat(1, 2L, "REGISTERED", true),
                2L, new Seat(2, 2L, "REGISTERED", true),
                3L, new Seat(3, 3L, "PAYMENT_PENDING", true),
                4L, new Seat(4, null, "WAITING", false),
                5L, new Seat(5, null, "WAITING", false));
        require(refill(1, Set.of(1L, 2L, 3L), choices, seats).equals(List.of(
                new Move(2, 2L, 1), new Move(3, 3L, 2), new Move(4, null, 3))), "strict priority chain");
        require(refill(1, Set.of(1L, 3L), choices, seats).equals(List.of(new Move(5, null, 1))),
                "skip closed or started source");
        var noConsent = new HashMap<>(seats);
        noConsent.put(2L, new Seat(2, 2L, "REGISTERED", false));
        require(refill(1, Set.of(1L, 2L, 3L), choices, noConsent).equals(List.of(new Move(5, null, 1))),
                "skip without consent");
    }

    private static void compareWithExhaustiveSearch() {
        Random random = new Random(7);
        for (int test = 0; test < 200; test++) {
            List<Candidate> bands = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                int min = 1 + random.nextInt(2);
                bands.add(band(i + 1, min, min + random.nextInt(2), random.nextInt(3)));
            }
            List<Choice> choices = new ArrayList<>();
            List<List<Choice>> byPerson = new ArrayList<>();
            for (long person = 1; person <= 5; person++) {
                var slots = new ArrayList<>(List.of(1L, 2L, 3L));
                Collections.shuffle(slots, random);
                var preferences = new ArrayList<Choice>();
                int size = random.nextInt(4);
                for (int i = 0; i < size; i++) {
                    var choice = new Choice(choices.size() + 1L, person, slots.get(i), i + 1);
                    choices.add(choice);
                    preferences.add(choice);
                }
                byPerson.add(preferences);
            }
            int limit = 1 + random.nextInt(3);
            for (Method method : Method.values()) {
                List<Choice> expected = exhaustive(bands, byPerson, limit, method, 0, new ArrayList<>());
                var actual = select(bands, choices, limit, method).assigned();
                require(new HashSet<>(actual).equals(new HashSet<>(expected)), "exhaustive case " + test + " " + method);
            }
        }
    }

    private static List<Choice> exhaustive(List<Candidate> bands, List<List<Choice>> people, int limit,
                                           Method method, int index, List<Choice> current) {
        if (index == people.size()) {
            List<Candidate> opened = new ArrayList<>();
            for (Candidate band : bands) {
                long count = current.stream().filter(c -> c.slot() == band.id()).count();
                if (count == 0) continue;
                if (count < band.minimum() || count > band.capacity() || opened.stream().anyMatch(band::overlaps)) {
                    return List.of();
                }
                opened.add(band);
            }
            return opened.size() <= limit ? List.copyOf(current) : List.of();
        }
        List<Choice> best = exhaustive(bands, people, limit, method, index + 1, current);
        for (Choice preference : people.get(index)) {
            current.add(preference);
            List<Choice> option = exhaustive(bands, people, limit, method, index + 1, current);
            current.removeLast();
            if (compare(option, best, method) > 0) best = option;
        }
        return best;
    }

    private static int compare(List<Choice> a, List<Choice> b, Method method) {
        int count = Integer.compare(a.size(), b.size());
        if (count != 0) return count;
        if (method == Method.POINTS) {
            int points = Integer.compare(a.stream().mapToInt(c -> 4 - c.rank()).sum(),
                    b.stream().mapToInt(c -> 4 - c.rank()).sum());
            if (points != 0) return points;
        } else {
            for (int rank = 1; rank <= 3; rank++) {
                int selected = rank;
                int difference = Long.compare(a.stream().filter(c -> c.rank() == selected).count(),
                        b.stream().filter(c -> c.rank() == selected).count());
                if (difference != 0) return difference;
            }
        }
        var left = a.stream().map(Choice::receipt).sorted().toList();
        var right = b.stream().map(Choice::receipt).sorted().toList();
        for (int i = 0; i < left.size(); i++) {
            int older = Long.compare(right.get(i), left.get(i));
            if (older != 0) return older;
        }
        return 0;
    }

    private static void require(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
