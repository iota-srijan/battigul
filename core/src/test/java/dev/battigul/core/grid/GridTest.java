package dev.battigul.core.grid;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GridTest {

    final Grid city = new CityPlan(2, 3, 4, 10, 80).build();

    @Test
    void everyLevelAnswersHomeCountTheSameWay() {
        GridElement home = city.home("S1-F1-T1-H01").orElseThrow();
        assertThat(home.homeCount()).isEqualTo(1);
        assertThat(city.requireNode("S1-F1-T1").homeCount()).isEqualTo(10);
        assertThat(city.requireNode("S1-F1").homeCount()).isEqualTo(40);
        assertThat(city.requireNode("S1").homeCount()).isEqualTo(120);
    }

    @Test
    void findsTheWayUpAndDown() {
        GridNode t = city.requireNode("S2-F3-T4");
        assertThat(t.pathToRoot()).extracting(GridNode::id).containsExactly("S2-F3-T4", "S2-F3", "S2");
        assertThat(t.ancestor(NodeKind.SUBSTATION).id()).isEqualTo("S2");
        assertThat(t.isUnder("S2-F3")).isTrue();
        assertThat(t.isUnder("S2-F1")).isFalse();
        assertThat(city.requireNode("S2").all(NodeKind.TRANSFORMER)).hasSize(12);
    }

    @Test
    void builderRejectsABrokenTree() {
        Grid.Builder b = Grid.builder().node("S1", NodeKind.SUBSTATION, null, 0, 0);
        assertThatThrownBy(() -> b.node("T1", NodeKind.TRANSFORMER, "S1", 0, 0)).hasMessageContaining("one level above");
        assertThatThrownBy(() -> b.node("F1", NodeKind.FEEDER, "nope", 0, 0)).hasMessageContaining("one level above");
        assertThatThrownBy(() -> b.node("S1", NodeKind.SUBSTATION, null, 0, 0)).hasMessageContaining("duplicate");
        assertThatThrownBy(() -> b.home(new Home("H", "S1", true, false))).hasMessageContaining("needs a transformer");
        assertThat(b.build().nodes()).hasSize(1);
    }
}
