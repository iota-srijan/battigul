package dev.battigul.core.outage;

import dev.battigul.core.grid.NodeKind;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutageTest {

    static final Instant T = Instant.parse("2026-12-19T21:00:00Z");

    final Outage outage = Outage.open(1, "S1-F1-T1", NodeKind.TRANSFORMER, 50, T);

    @Test
    void theNormalLife() {
        outage.confirm(T.plusSeconds(5));
        outage.assignCrew("C1", T.plusSeconds(10));
        outage.restore(T.plusSeconds(600));
        outage.close(T.plusSeconds(900));
        assertThat(outage.status()).isEqualTo(OutageStatus.CLOSED);
        assertThat(outage.drainEvents()).extracting(OutageEvent::type).containsExactly(
                OutageEvent.Type.SUSPECTED, OutageEvent.Type.CONFIRMED, OutageEvent.Type.CREW_ASSIGNED,
                OutageEvent.Type.RESTORED, OutageEvent.Type.CLOSED);
        assertThat(outage.drainEvents()).isEmpty();
    }

    @Test
    void forbiddenMovesFailAndChangeNothing() {
        assertThatThrownBy(() -> outage.assignCrew("C1", T)).isInstanceOf(IllegalTransitionException.class)
                .hasMessage("cannot assign a crew to an outage that is SUSPECTED");
        assertThat(outage.crewId()).isNull();
        outage.confirm(T);
        outage.assignCrew("C1", T);
        assertThatThrownBy(() -> outage.assignCrew("C2", T)).isInstanceOf(IllegalTransitionException.class);
        assertThat(outage.crewId()).isEqualTo("C1");
        outage.restore(T);
        assertThatThrownBy(() -> outage.mergeInto(9, T)).isInstanceOf(IllegalTransitionException.class);
        assertThat(outage.parentOutageId()).isNull();
    }

    @Test
    void aMergedOutageIsFinishedAndPointsAtItsParent() {
        outage.mergeInto(99, T.plusSeconds(8));
        assertThat(outage.status().isOpen()).isFalse();
        assertThat(outage.parentOutageId()).isEqualTo(99);
        assertThatThrownBy(() -> outage.restore(T)).isInstanceOf(IllegalTransitionException.class);
    }
}
