package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;
import static kr.moimyeon.api.RankedAllocator.*;

class ConsentPolicyTest {
    private Candidate band(long id, int hour) {
        var start = LocalDateTime.of(2030, 1, 10, hour, 0);
        return new Candidate(id, "B" + id, 2, 3, List.of(new Session(start, start.plusHours(1))));
    }

    @ParameterizedTest
    @EnumSource(Method.class)
    void consentAndRankAreIndependent(Method method) {
        var choices = List.of(new Choice(1, 1, 1, 1), new Choice(2, 1, 2, 2),
                new Choice(3, 2, 2, 1));
        var plan = ConsentPolicy.committedPlan(List.of(band(1,10), band(2,14)), choices, Set.of(2L,3L), 2, method);
        assertEquals(List.of(2L), plan.opened());
        assertEquals(2, plan.assigned().size());
        assertEquals(2, plan.assigned().stream().filter(c -> c.application() == 1).findFirst().orElseThrow().rank());
    }

    @Test
    void pendingConsentDoesNotMeetMinimum() {
        var choices = List.of(new Choice(1,1,1,1), new Choice(2,2,1,1));
        assertTrue(ConsentPolicy.committedPlan(List.of(band(1,10)), choices, Set.of(1L), 1, Method.POINTS).opened().isEmpty());
    }

    @Test
    void lastOfferMustHaveOneHourBeforeCutoff() {
        Candidate candidate = band(1,10);
        assertEquals(LocalDateTime.of(2030,1,9,18,0), ConsentPolicy.cutoff(candidate));
        assertTrue(ConsentPolicy.canOffer(candidate, LocalDateTime.of(2030,1,9,17,0)));
        assertFalse(ConsentPolicy.canOffer(candidate, LocalDateTime.of(2030,1,9,17,0,1)));
    }

    @Test
    void upwardMoveOnly() {
        assertTrue(ConsentPolicy.higher(null,3));
        assertTrue(ConsentPolicy.higher(3,2));
        assertFalse(ConsentPolicy.higher(2,3));
        assertFalse(ConsentPolicy.higher(2,2));
    }

    @Test
    void originalAllocatorRegression() {
        RankedAllocatorCheck.main(new String[0]);
    }
}
