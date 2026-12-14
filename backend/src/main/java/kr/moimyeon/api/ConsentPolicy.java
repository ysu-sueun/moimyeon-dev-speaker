package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import static kr.moimyeon.api.RankedAllocator.*;

/** Pure decisions shared by the service and boundary tests. */
final class ConsentPolicy {
    private ConsentPolicy() {}

    static LocalDateTime cutoff(Candidate candidate) {
        return candidate.sessions().getFirst().startsAt().toLocalDate().minusDays(1).atTime(18, 0);
    }

    static boolean canOffer(Candidate candidate, LocalDateTime now) {
        return !now.plusHours(1).isAfter(cutoff(candidate));
    }

    static Plan committedPlan(List<Candidate> candidates, List<Choice> choices,
                              Set<Long> consentedReceipts, int limit, Method method) {
        return RankedAllocator.select(candidates,
                choices.stream().filter(c -> consentedReceipts.contains(c.receipt())).toList(), limit, method);
    }

    static boolean higher(Integer currentRank, int targetRank) {
        return currentRank == null || targetRank < currentRank;
    }
}
