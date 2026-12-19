package dev.battigul.core.crew;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DispatchPlannerTest {

    static final Instant NOW = Instant.parse("2026-12-19T21:00:00Z");

    final Crew near = new Crew("C1", "S1", 21.20, 81.60, 4);
    final Crew far = new Crew("C2", "S1", 21.25, 81.65, 0);

    static Job job(long id, int homes, int waitedMinutes) {
        return new Job(id, "S1", 21.20, 81.61, homes, NOW.minusSeconds(waitedMinutes * 60L));
    }

    @Test
    void strategiesChooseDifferently() {
        assertThat(CrewSelector.NEAREST.choose(job(1, 50, 0), List.of(far, near))).contains(near);
        assertThat(CrewSelector.LEAST_BUSY.choose(job(1, 50, 0), List.of(far, near))).contains(far);
        assertThat(CrewSelector.NEAREST.choose(job(1, 50, 0), List.of())).isEmpty();
    }

    @Test
    void theBiggerOutageGetsTheOnlyCrewAndNoCrewIsUsedTwice() {
        var plan = new DispatchPlanner(CrewSelector.NEAREST).plan(List.of(job(1, 50, 0), job(2, 250, 0)), j -> List.of(near), NOW);
        assertThat(plan).hasSize(1);
        assertThat(plan.getFirst().job().outageId()).isEqualTo(2);
    }

    @Test
    void waitingLongEnoughBeatsSize() {
        var plan = new DispatchPlanner(CrewSelector.NEAREST).plan(List.of(job(1, 50, 150), job(2, 250, 0)), j -> List.of(near), NOW);
        assertThat(plan.getFirst().job().outageId()).as("50 x (1 + 150/30) = 300 > 250").isEqualTo(1);
    }
}
