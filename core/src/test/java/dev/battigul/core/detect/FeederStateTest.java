package dev.battigul.core.detect;

import dev.battigul.core.grid.CityPlan;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static dev.battigul.core.signal.SignalType.CITIZEN_NO_POWER;
import static dev.battigul.core.signal.SignalType.CITIZEN_POWER_BACK;
import static dev.battigul.core.signal.SignalType.CREW_FIXED;
import static dev.battigul.core.signal.SignalType.HEARTBEAT;
import static dev.battigul.core.signal.SignalType.POWER_LOST;
import static dev.battigul.core.signal.SignalType.POWER_RESTORED;
import static org.assertj.core.api.Assertions.assertThat;

class FeederStateTest {

    static final Instant T0 = Instant.parse("2026-12-19T21:00:00Z");
    static final DetectionSettings SETTINGS = DetectionSettings.defaults();

    /** One feeder, 5 transformers of 10 homes, every home metered. */
    final Grid metered = new CityPlan(1, 1, 5, 10, 100).build();
    final Grid unmetered = new CityPlan(1, 1, 5, 10, 0).build();

    static FeederState state(Grid grid) {
        return new FeederState(grid.requireNode("S1-F1"), SETTINGS, CombinedRule.of(SETTINGS));
    }

    static Signal signal(SignalType type, String target, Instant at) {
        return new Signal(type + target + at, type, target, at, at, null);
    }

    static String home(int t, int h) {
        return "S1-F1-T%d-H%02d".formatted(t, h);
    }

    @Test
    void sixOfTenMetersDarkMeansTheTransformerIsDark() {
        FeederState s = state(metered);
        for (int h = 1; h <= 5; h++) {
            s.apply(signal(POWER_LOST, home(1, h), T0));
        }
        assertThat(s.verdicts(T0)).containsEntry("S1-F1-T1", Verdict.SUSPECT);
        s.apply(signal(POWER_LOST, home(1, 6), T0));
        assertThat(s.verdicts(T0)).containsEntry("S1-F1-T1", Verdict.DARK).containsEntry("S1-F1-T2", Verdict.NO_EVIDENCE);
    }

    @Test
    void duplicatesAndLateMessagesChangeNothing() {
        FeederState s = state(metered);
        assertThat(s.apply(signal(POWER_LOST, home(1, 1), T0))).isTrue();
        assertThat(s.apply(signal(POWER_LOST, home(1, 1), T0))).isFalse();
        assertThat(s.apply(signal(POWER_RESTORED, home(1, 1), T0.plusSeconds(60)))).isTrue();
        assertThat(s.apply(signal(POWER_LOST, home(1, 1), T0.plusSeconds(30)))).as("arrived late").isFalse();
        assertThat(s.evidence(s.feeder().nodes().getFirst(), T0.plusSeconds(60)).meterDark()).isZero();
    }

    @Test
    void anyArrivalOrderGivesTheSameResult() {
        List<Signal> signals = new ArrayList<>();
        Random random = new Random(7);
        SignalType[] types = {POWER_LOST, HEARTBEAT, POWER_RESTORED, CITIZEN_NO_POWER, CITIZEN_POWER_BACK};
        for (int i = 0; i < 400; i++) {
            signals.add(signal(types[random.nextInt(types.length)], home(1 + i % 5, 1 + random.nextInt(10)), T0.plusMillis(i)));
        }
        Instant now = T0.plusSeconds(1);
        // Meter and citizen facts are compared on their own: a heartbeat that clears a complaint is a one-way hint.
        List<Signal> metersOnly = signals.stream().filter(x -> x.type().code() <= 3).toList();
        FeederState inOrder = state(metered);
        metersOnly.forEach(inOrder::apply);
        for (int round = 0; round < 20; round++) {
            List<Signal> shuffled = new ArrayList<>(metersOnly);
            shuffled.addAll(metersOnly.subList(0, 50)); // duplicates
            Collections.shuffle(shuffled, random);
            FeederState s = state(metered);
            shuffled.forEach(s::apply);
            for (GridNode t : s.feeder().nodes()) {
                assertThat(s.evidence(t, now)).isEqualTo(inOrder.evidence(t, now));
            }
        }
    }

    @Test
    void fivePeopleAreEnoughWhereThereAreNoMeters() {
        FeederState s = state(unmetered);
        s.apply(signal(CITIZEN_NO_POWER, home(2, 1), T0));
        assertThat(s.verdicts(T0)).containsEntry("S1-F1-T2", Verdict.NO_EVIDENCE);
        s.apply(signal(CITIZEN_NO_POWER, home(2, 2), T0));
        assertThat(s.verdicts(T0)).containsEntry("S1-F1-T2", Verdict.SUSPECT);
        for (int h = 3; h <= 5; h++) {
            s.apply(signal(CITIZEN_NO_POWER, home(2, h), T0));
        }
        assertThat(s.verdicts(T0)).containsEntry("S1-F1-T2", Verdict.DARK);
        assertThat(s.verdicts(T0.plus(Duration.ofMinutes(11)))).as("reports expire, but that is not proof of power")
                .containsEntry("S1-F1-T2", Verdict.NO_EVIDENCE);
    }

    @Test
    void onePersonReportingTwiceCountsOnce() {
        FeederState s = state(unmetered);
        for (int i = 0; i < 10; i++) {
            s.apply(signal(CITIZEN_NO_POWER, home(1, 1), T0.plusSeconds(i)));
        }
        assertThat(s.evidence(s.feeder().nodes().getFirst(), T0.plusSeconds(10)).citizenDark()).isEqualTo(1);
    }

    @Test
    void silenceAloneIsNotAnOutage() {
        FeederState s = state(metered);
        for (int h = 1; h <= 10; h++) {
            s.apply(signal(HEARTBEAT, home(1, h), T0));
        }
        Instant later = T0.plus(Duration.ofMinutes(40));
        assertThat(s.verdicts(later)).containsEntry("S1-F1-T1", Verdict.NO_EVIDENCE);
        for (int h = 1; h <= 3; h++) {
            s.apply(signal(POWER_LOST, home(1, h), later));
        }
        assertThat(s.verdicts(later)).as("3 dark + 7 silent").containsEntry("S1-F1-T1", Verdict.DARK);
    }

    @Test
    void aHeartbeatAfterAComplaintMeansTheFaultIsInsideTheHouse() {
        FeederState s = state(metered);
        s.apply(signal(CITIZEN_NO_POWER, home(1, 1), T0));
        assertThat(s.evidence(s.feeder().nodes().getFirst(), T0).citizenDark()).isEqualTo(1);
        s.apply(signal(HEARTBEAT, home(1, 1), T0.plusSeconds(5)));
        assertThat(s.evidence(s.feeder().nodes().getFirst(), T0.plusSeconds(5)).citizenDark()).isZero();
    }

    @Test
    void aRepairClearsOldComplaintsButNotMeters() {
        FeederState s = state(metered);
        s.apply(signal(POWER_LOST, home(1, 1), T0));
        s.apply(signal(CITIZEN_NO_POWER, home(1, 2), T0));
        s.apply(signal(CITIZEN_NO_POWER, home(2, 2), T0));
        s.apply(signal(CREW_FIXED, "S1-F1-T1", T0.plusSeconds(60)));
        Evidence t1 = s.evidence(s.feeder().nodes().getFirst(), T0.plusSeconds(60));
        assertThat(t1.citizenDark()).isZero();
        assertThat(t1.meterDark()).isEqualTo(1);
        assertThat(s.evidence(s.feeder().nodes().get(1), T0.plusSeconds(60)).citizenDark()).isEqualTo(1);
    }

    @Test
    void comesBackFromACheckpoint() {
        FeederState before = state(metered);
        for (int h = 1; h <= 7; h++) {
            before.apply(signal(POWER_LOST, home(1, h), T0));
        }
        before.apply(signal(CITIZEN_NO_POWER, home(2, 1), T0));
        FeederState after = state(metered);
        after.restore(before.save(), T0.plusSeconds(5));
        assertThat(after.verdicts(T0.plusSeconds(5))).isEqualTo(before.verdicts(T0.plusSeconds(5)));
        assertThat(after.apply(signal(POWER_LOST, home(1, 1), T0))).as("replayed signal").isFalse();
    }

    @Test
    void ignoresHomesOfOtherFeeders() {
        assertThat(state(metered).apply(signal(POWER_LOST, "S9-F9-T9-H01", T0))).isFalse();
    }
}
