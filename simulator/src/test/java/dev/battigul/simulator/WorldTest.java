package dev.battigul.simulator;

import dev.battigul.core.grid.CityPlan;
import dev.battigul.core.grid.Home;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorldTest {

    final World world = new World(new CityPlan(1, 2, 3, 10, 80).build());

    @Test
    void aSecondFaultKeepsItsHomesDarkAfterTheFirstIsRepaired() {
        assertThat(world.breakNode("S1-F1")).hasSize(30);
        assertThat(world.breakNode("S1-F1-T2")).as("they were dark already").isEmpty();
        assertThat(world.repairNode("S1-F1")).hasSize(20);
        Home stillDark = world.grid().home("S1-F1-T2-H01").orElseThrow();
        assertThat(world.hasPower(stillDark)).isFalse();
        assertThat(world.repairNode("S1-F1-T2")).hasSize(10);
        assertThat(world.repairNode("S1-F1-T2")).isEmpty();
    }

    @Test
    void percentilesPickRealValues() {
        long[] nanos = java.util.stream.LongStream.rangeClosed(1, 100).map(ms -> ms * 1_000_000).toArray();
        Latencies l = Latencies.ofNanos(List.of(nanos));
        assertThat(l.p50()).isEqualTo(50);
        assertThat(l.p99()).isEqualTo(99);
        assertThat(l.max()).isEqualTo(100);
    }
}
