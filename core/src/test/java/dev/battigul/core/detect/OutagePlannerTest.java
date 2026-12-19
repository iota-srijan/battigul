package dev.battigul.core.detect;

import dev.battigul.core.grid.CityPlan;
import dev.battigul.core.grid.Grid;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static dev.battigul.core.detect.Verdict.DARK;
import static dev.battigul.core.detect.Verdict.NO_EVIDENCE;
import static dev.battigul.core.detect.Verdict.POWERED;
import static dev.battigul.core.detect.Verdict.SUSPECT;
import static org.assertj.core.api.Assertions.assertThat;

class OutagePlannerTest {

    static final Instant NOW = Instant.parse("2026-12-19T21:00:00Z");

    final Grid city = new CityPlan(1, 3, 5, 10, 100).build();
    final OutagePlanner planner = new OutagePlanner(DetectionSettings.defaults());
    final Map<String, Verdict> verdicts = new HashMap<>();
    final Map<String, OpenOutage> open = new HashMap<>();
    final Map<String, Instant> restored = new HashMap<>();

    List<Decision> plan() {
        return planner.plan(city.requireNode("S1"), verdicts, open, restored, NOW);
    }

    void openOutage(long id, String node, boolean suspected) {
        open.put(node, new OpenOutage(id, node, suspected, NOW.minusSeconds(30)));
    }

    @Test
    void aDarkTransformerOpensOneOutage() {
        verdicts.put("S1-F1-T2", DARK);
        assertThat(plan()).containsExactly(new Decision.Open("S1-F1-T2", false));
    }

    @Test
    void suspicionIsOnlyForTransformersAndCanBeConfirmedOrDropped() {
        verdicts.putAll(Map.of("S1-F1-T2", SUSPECT, "S1-F1", SUSPECT));
        assertThat(plan()).containsExactly(new Decision.Open("S1-F1-T2", true));

        openOutage(7, "S1-F1-T2", true);
        assertThat(plan()).isEmpty();
        verdicts.put("S1-F1-T2", DARK);
        assertThat(plan()).containsExactly(new Decision.Confirm("S1-F1-T2", 7));
        verdicts.put("S1-F1-T2", POWERED);
        assertThat(plan()).containsExactly(new Decision.Dismiss("S1-F1-T2", 7));
    }

    @Test
    void aDarkFeederSwallowsItsTransformerOutages() {
        verdicts.putAll(Map.of("S1-F1", DARK, "S1-F1-T1", DARK, "S1-F1-T2", DARK, "S1-F1-T3", DARK));
        openOutage(1, "S1-F1-T1", false);
        openOutage(2, "S1-F1-T2", true);
        openOutage(3, "S1-F2-T1", false);
        assertThat(plan()).containsExactlyInAnyOrder(
                new Decision.Open("S1-F1", false),
                new Decision.Merge("S1-F1-T1", 1, "S1-F1"),
                new Decision.Merge("S1-F1-T2", 2, "S1-F1"));
    }

    @Test
    void aDarkSubstationSwallowsEverythingBelow() {
        verdicts.put("S1", DARK);
        openOutage(1, "S1-F1", false);
        openOutage(2, "S1-F3-T4", false);
        assertThat(plan()).containsExactlyInAnyOrder(
                new Decision.Open("S1", false),
                new Decision.Merge("S1-F1", 1, "S1"),
                new Decision.Merge("S1-F3-T4", 2, "S1"));
    }

    @Test
    void nothingNewOpensBelowAnOpenOutage() {
        openOutage(1, "S1-F1", false);
        verdicts.putAll(Map.of("S1-F1", SUSPECT, "S1-F1-T1", DARK));
        assertThat(plan()).isEmpty();
    }

    @Test
    void homesThatStayDarkAfterARepairGetTheirOwnOutageOnceThingsSettle() {
        openOutage(1, "S1-F1", false);
        verdicts.putAll(Map.of("S1-F1", POWERED, "S1-F1-T5", DARK));
        assertThat(plan()).as("give the others time to come back").containsExactly(new Decision.Restore("S1-F1", 1));

        open.clear();
        restored.put("S1-F1", NOW.minusSeconds(10));
        assertThat(plan()).isEmpty();
        restored.put("S1-F1", NOW.minusSeconds(61));
        assertThat(plan()).containsExactly(new Decision.Open("S1-F1-T5", false));
    }

    @Test
    void silenceNeverClosesAConfirmedOutage() {
        openOutage(1, "S1-F1-T1", false);
        verdicts.put("S1-F1-T1", NO_EVIDENCE);
        assertThat(plan()).isEmpty();
        open.put("S1-F1-T1", new OpenOutage(1, "S1-F1-T1", true, NOW.minusSeconds(3600)));
        assertThat(plan()).containsExactly(new Decision.Dismiss("S1-F1-T1", 1));
    }

    @Test
    void leavesNodesAloneThatAnotherDetectorJudges() {
        open.put("S1-F2-T1", new OpenOutage(1, "S1-F2-T1", true, NOW.minusSeconds(3600)));
        verdicts.put("S1-F1", POWERED);
        assertThat(plan()).isEmpty();
    }

    @Test
    void parentRuleNeedsTwoDarkChildrenAndAMajority() {
        assertThat(ParentRule.judge(List.of(DARK, DARK, DARK, POWERED, POWERED))).isEqualTo(DARK);
        assertThat(ParentRule.judge(List.of(DARK, DARK, POWERED, POWERED, POWERED))).isEqualTo(POWERED);
        assertThat(ParentRule.judge(List.of(DARK))).isEqualTo(SUSPECT);
        assertThat(ParentRule.judge(List.of(DARK, DARK, NO_EVIDENCE, NO_EVIDENCE, NO_EVIDENCE))).isEqualTo(SUSPECT);
        assertThat(ParentRule.judge(List.of(NO_EVIDENCE, NO_EVIDENCE))).isEqualTo(NO_EVIDENCE);
    }
}
