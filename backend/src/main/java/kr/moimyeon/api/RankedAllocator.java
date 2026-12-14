package kr.moimyeon.api;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.*;

final class RankedAllocator {
    enum Method { LEXICOGRAPHIC, POINTS }
    record Session(LocalDateTime startsAt, LocalDateTime endsAt) {
        boolean overlaps(Session other) {
            return startsAt.isBefore(other.endsAt) && other.startsAt.isBefore(endsAt);
        }
    }
    record Candidate(long id, String label, int minimum, int capacity, List<Session> sessions) {
        boolean overlaps(Candidate other) {
            return sessions.stream().anyMatch(a -> other.sessions.stream().anyMatch(a::overlaps));
        }
    }
    record Choice(long receipt, long application, long slot, int rank) {}
    record Plan(List<Long> opened, List<Choice> assigned, BigInteger score) {}
    record Seat(long application, Long slot, String state, boolean allowMove) {}
    record Move(long application, Long from, long to) {}

    static Plan select(List<Candidate> candidates, List<Choice> preferences, int limit, Method method) {
        List<Choice> choices = preferences.stream().sorted(Comparator.comparingLong(Choice::receipt)).toList();
        int ranks = choices.stream().mapToInt(Choice::rank).max().orElse(0);
        List<Long> people = choices.stream().map(Choice::application).distinct().toList();
        BigInteger base = BigInteger.valueOf(people.size() + 1L);
        // Encode receipt priority below the entire preference score.
        BigInteger scale = BigInteger.ONE.shiftLeft(choices.size());
        // For each candidate set, meeting a minimum dominates every preference gain.
        BigInteger quota = scale.multiply(base.pow(ranks + 2));
        Map<Long, BigInteger> weights = new HashMap<>();
        for (int i = 0; i < choices.size(); i++) {
            Choice choice = choices.get(i);
            BigInteger preference = method == Method.POINTS
                    ? BigInteger.valueOf(ranks - choice.rank + 1L) : base.pow(ranks - choice.rank);
            weights.put(choice.receipt, preference.multiply(scale)
                    .add(BigInteger.ONE.shiftLeft(choices.size() - i - 1)));
        }
        Plan best = new Plan(List.of(), List.of(), BigInteger.ZERO);
        for (int mask = 1; mask < (1 << candidates.size()); mask++) {
            if (Integer.bitCount(mask) > limit) continue;
            List<Candidate> opened = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                if ((mask & (1 << i)) != 0) opened.add(candidates.get(i));
            }
            if (!compatible(opened)) continue;
            Plan next = assign(opened, people, choices, weights, quota);
            if (next != null && (next.assigned.size() > best.assigned.size()
                    || (next.assigned.size() == best.assigned.size()
                        && next.score.compareTo(best.score) > 0))) best = next;
        }
        return best;
    }

    private static boolean compatible(List<Candidate> candidates) {
        for (int i = 0; i < candidates.size(); i++) {
            for (int j = i + 1; j < candidates.size(); j++) {
                if (candidates.get(i).overlaps(candidates.get(j))) return false;
            }
        }
        return true;
    }

    private static Plan assign(List<Candidate> candidates, List<Long> people, List<Choice> choices,
                               Map<Long, BigInteger> weights, BigInteger quota) {
        int sink = 1 + people.size() + candidates.size();
        Network network = new Network(sink + 1);
        Map<Long, Integer> personNodes = new HashMap<>();
        Map<Long, Integer> slotNodes = new HashMap<>();
        List<Edge> minimums = new ArrayList<>();
        Map<Choice, Edge> selectable = new LinkedHashMap<>();
        for (int i = 0; i < people.size(); i++) {
            personNodes.put(people.get(i), i + 1);
            network.add(0, i + 1, 1, BigInteger.ZERO);
        }
        for (int i = 0; i < candidates.size(); i++) {
            Candidate slot = candidates.get(i);
            int node = people.size() + i + 1;
            slotNodes.put(slot.id, node);
            minimums.add(network.add(node, sink, slot.minimum, quota.negate()));
            network.add(node, sink, slot.capacity - slot.minimum, BigInteger.ZERO);
        }
        for (Choice choice : choices) {
            Integer slot = slotNodes.get(choice.slot);
            if (slot != null) selectable.put(choice, network.add(personNodes.get(choice.application),
                    slot, 1, weights.get(choice.receipt).negate()));
        }
        while (network.augment(sink)) {
            // Each path assigns one more person, with residual edges allowing reassignment.
        }
        if (minimums.stream().anyMatch(edge -> edge.remaining != 0)) return null;
        List<Choice> assigned = selectable.entrySet().stream().filter(e -> e.getValue().remaining == 0)
                .map(Map.Entry::getKey).toList();
        BigInteger score = assigned.stream().map(c -> weights.get(c.receipt))
                .reduce(BigInteger.ZERO, BigInteger::add);
        return new Plan(candidates.stream().map(Candidate::id).toList(), assigned, score);
    }

    static List<Move> refill(long vacancy, Set<Long> movableSlots, List<Choice> preferences,
                             Map<Long, Seat> current) {
        List<Choice> choices = preferences.stream().sorted(Comparator.comparingLong(Choice::receipt)).toList();
        Map<Long, Map<Long, Integer>> ranks = new HashMap<>();
        for (Choice choice : choices) {
            ranks.computeIfAbsent(choice.application, ignored -> new HashMap<>())
                    .put(choice.slot, choice.rank);
        }
        Map<Long, Seat> seats = new HashMap<>(current);
        List<Move> moves = new ArrayList<>();
        while (true) {
            Choice selected = null;
            for (Choice choice : choices) {
                if (choice.slot != vacancy) continue;
                Seat seat = seats.get(choice.application);
                if (seat == null) continue;
                if ("WAITING".equals(seat.state) && seat.slot == null) {
                    selected = choice;
                    break;
                }
                if (("REGISTERED".equals(seat.state) || "PAYMENT_PENDING".equals(seat.state))
                        && seat.allowMove && seat.slot != null
                        && movableSlots.contains(seat.slot)
                        && choice.rank < ranks.get(choice.application).getOrDefault(seat.slot, 0)) {
                    selected = choice;
                    break;
                }
            }
            if (selected == null) return moves;
            Seat seat = seats.get(selected.application);
            moves.add(new Move(seat.application, seat.slot, vacancy));
            if (seat.slot == null) return moves;
            seats.put(seat.application, new Seat(seat.application, vacancy, seat.state, true));
            vacancy = seat.slot;
        }
    }

    private static final class Edge {
        final int to;
        final int reverse;
        final BigInteger cost;
        int remaining;

        Edge(int to, int reverse, int remaining, BigInteger cost) {
            this.to = to;
            this.reverse = reverse;
            this.remaining = remaining;
            this.cost = cost;
        }
    }

    private static final class Network {
        final List<List<Edge>> graph = new ArrayList<>();
        Network(int size) {
            for (int i = 0; i < size; i++) graph.add(new ArrayList<>());
        }

        Edge add(int from, int to, int capacity, BigInteger cost) {
            Edge edge = new Edge(to, graph.get(to).size(), capacity, cost);
            graph.get(to).add(new Edge(from, graph.get(from).size(), 0, cost.negate()));
            graph.get(from).add(edge);
            return edge;
        }

        boolean augment(int sink) {
            int size = graph.size();
            BigInteger[] distance = new BigInteger[size];
            int[] previousNode = new int[size];
            Edge[] previousEdge = new Edge[size];
            boolean[] queued = new boolean[size];
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(0);
            queued[0] = true;
            distance[0] = BigInteger.ZERO;
            while (!queue.isEmpty()) {
                int from = queue.remove();
                queued[from] = false;
                for (Edge edge : graph.get(from)) {
                    if (edge.remaining == 0) continue;
                    BigInteger next = distance[from].add(edge.cost);
                    if (distance[edge.to] != null && next.compareTo(distance[edge.to]) >= 0) continue;
                    distance[edge.to] = next;
                    previousNode[edge.to] = from;
                    previousEdge[edge.to] = edge;
                    if (!queued[edge.to]) {
                        queue.add(edge.to);
                        queued[edge.to] = true;
                    }
                }
            }
            if (distance[sink] == null) return false;
            for (int node = sink; node != 0; node = previousNode[node]) {
                Edge edge = previousEdge[node];
                edge.remaining--;
                graph.get(edge.to).get(edge.reverse).remaining++;
            }
            return true;
        }
    }
}
