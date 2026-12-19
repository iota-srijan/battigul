package dev.battigul.core.report;

import dev.battigul.core.grid.CityPlan;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.report.ReportDecision.Outcome;
import dev.battigul.core.report.ReportRequest.Kind;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ReportChainTest {

    final Grid city = new CityPlan(1, 1, 2, 10, 80).build();
    final Set<String> seen = new HashSet<>();
    boolean underLimit = true;
    Instant plannedUntil;

    final ReportChain chain = new ReportChain(List.of(
            Checks.rateLimit(client -> underLimit),
            Checks.knownHome(city),
            Checks.connected(city),
            Checks.plannedWork((home, at) -> Optional.ofNullable(plannedUntil)),
            Checks.notDuplicate((home, kind, at) -> seen.add(home + kind))));

    Outcome report(String home, Kind kind) {
        return chain.decide(new ReportRequest(home, kind, "phone-1", Instant.now())).outcome();
    }

    @Test
    void acceptsOnceThenSaysDuplicate() {
        assertThat(report("S1-F1-T1-H01", Kind.NO_POWER)).isEqualTo(Outcome.ACCEPTED);
        assertThat(report("S1-F1-T1-H01", Kind.NO_POWER)).isEqualTo(Outcome.DUPLICATE);
        assertThat(report("S1-F1-T1-H01", Kind.POWER_BACK)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void explainsWhyItIsNotAPowerCut() {
        assertThat(report("S1-F1-T1-H10", Kind.NO_POWER)).as("unpaid bill").isEqualTo(Outcome.DISCONNECTED);
        assertThat(report("nowhere", Kind.NO_POWER)).isEqualTo(Outcome.UNKNOWN_HOME);
        plannedUntil = Instant.now().plusSeconds(3600);
        assertThat(report("S1-F1-T1-H01", Kind.NO_POWER)).isEqualTo(Outcome.PLANNED_WORK);
        assertThat(report("S1-F1-T1-H01", Kind.POWER_BACK)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void aStoppedReportIsNotRemembered() {
        underLimit = false;
        assertThat(report("S1-F1-T1-H01", Kind.NO_POWER)).isEqualTo(Outcome.RATE_LIMITED);
        assertThat(seen).isEmpty();
    }
}
