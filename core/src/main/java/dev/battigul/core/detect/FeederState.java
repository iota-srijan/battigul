package dev.battigul.core.detect;

import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.Home;
import dev.battigul.core.signal.Signal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What we currently believe about every home on one feeder. Owned by exactly one thread, so it needs no locks.
 *
 * <p>The newest event time wins for each home. That one rule handles duplicates (same time, ignored), late messages
 * (older time, ignored) and replays after a crash (all ignored), in any order.
 */
public final class FeederState {

    private enum Power { UNKNOWN, ON, DARK }

    private static final class HomeState {
        Power meter = Power.UNKNOWN;
        Instant meterAt = Instant.MIN;
        Instant lastSeen;
        Power citizen = Power.UNKNOWN;
        Instant citizenAt = Instant.MIN;
    }

    private final GridNode feeder;
    private final DetectionSettings settings;
    private final DetectionRule rule;
    private final Map<String, GridNode> transformerOfHome = new HashMap<>();
    private final Map<String, HomeState> homes = new HashMap<>();

    public FeederState(GridNode feeder, DetectionSettings settings, DetectionRule rule) {
        this.feeder = feeder;
        this.settings = settings;
        this.rule = rule;
        for (GridNode t : feeder.nodes()) {
            for (Home h : t.homes()) {
                transformerOfHome.put(h.id(), t);
            }
        }
    }

    public GridNode feeder() {
        return feeder;
    }

    /** Returns true when the signal changed what we believe, so there is something to judge and to save. */
    public boolean apply(Signal s) {
        Instant at = s.effectiveTime();
        return switch (s.type()) {
            case POWER_LOST -> meter(s.targetId(), Power.DARK, at);
            case HEARTBEAT, POWER_RESTORED -> meter(s.targetId(), Power.ON, at);
            case CITIZEN_NO_POWER -> citizen(s.targetId(), Power.DARK, at);
            case CITIZEN_POWER_BACK -> citizen(s.targetId(), Power.ON, at);
            case CREW_FIXED -> forgetCitizenReports(s.targetId(), at);
            case UNKNOWN -> false;
        };
    }

    private boolean meter(String homeId, Power power, Instant at) {
        HomeState h = stateOf(homeId);
        if (h == null) {
            return false;
        }
        if (h.lastSeen == null || at.isAfter(h.lastSeen)) {
            h.lastSeen = at;
        }
        if (!at.isAfter(h.meterAt)) {
            return false;
        }
        boolean changed = h.meter != power;
        h.meter = power;
        h.meterAt = at;
        // The meter sees power after the person reported none: the fault was inside the house, or it is over.
        if (power == Power.ON && h.citizen == Power.DARK && at.isAfter(h.citizenAt)) {
            h.citizen = Power.UNKNOWN;
            changed = true;
        }
        return changed;
    }

    private boolean citizen(String homeId, Power power, Instant at) {
        HomeState h = stateOf(homeId);
        if (h == null || !at.isAfter(h.citizenAt)) {
            return false;
        }
        h.citizen = power;
        h.citizenAt = at;
        return true;
    }

    /** After a repair, complaints made before it say nothing about now. Meters are still believed. */
    private boolean forgetCitizenReports(String nodeId, Instant at) {
        boolean changed = false;
        for (Map.Entry<String, HomeState> e : homes.entrySet()) {
            HomeState h = e.getValue();
            if (h.citizen == Power.DARK && !h.citizenAt.isAfter(at) && transformerOfHome.get(e.getKey()).isUnder(nodeId)) {
                h.citizen = Power.UNKNOWN;
                changed = true;
            }
        }
        return changed;
    }

    /** Null when the home is not on this feeder. */
    private HomeState stateOf(String homeId) {
        return transformerOfHome.containsKey(homeId) ? homes.computeIfAbsent(homeId, k -> new HomeState()) : null;
    }

    public Evidence evidence(GridNode transformer, Instant now) {
        int metered = 0;
        int dark = 0;
        int on = 0;
        int silent = 0;
        int citizenDark = 0;
        int citizenBack = 0;
        Instant windowStart = now.minus(settings.citizenWindow());
        for (Home home : transformer.homes()) {
            if (home.metered()) {
                metered++;
            }
            HomeState h = homes.get(home.id());
            if (h == null) {
                continue;
            }
            if (home.metered()) {
                if (h.meter == Power.DARK) {
                    dark++;
                } else if (h.lastSeen != null && Duration.between(h.lastSeen, now).compareTo(settings.silentAfter()) > 0) {
                    silent++;
                } else if (h.meter == Power.ON) {
                    on++;
                }
            }
            if (h.citizen != Power.UNKNOWN && h.citizenAt.isAfter(windowStart)) {
                if (h.citizen == Power.DARK) {
                    citizenDark++;
                } else {
                    citizenBack++;
                }
            }
        }
        return new Evidence(transformer.homes().size(), metered, dark, on, silent, citizenDark, citizenBack);
    }

    /** Verdict for each transformer and for the feeder itself, keyed by node id. */
    public Map<String, Verdict> verdicts(Instant now) {
        Map<String, Verdict> result = new LinkedHashMap<>();
        for (GridNode t : feeder.nodes()) {
            result.put(t.id(), rule.judge(evidence(t, now)));
        }
        result.put(feeder.id(), ParentRule.judge(new ArrayList<>(result.values())));
        return result;
    }

    /** One home in a checkpoint. Times are epoch millis; null means nothing known. */
    public record SavedHome(String id, String meter, Long meterAt, String citizen, Long citizenAt) {
    }

    /** Every home that has said anything. Last-seen times are left out: see {@link #restore}. */
    public List<SavedHome> save() {
        List<SavedHome> saved = new ArrayList<>();
        homes.forEach((id, h) -> saved.add(new SavedHome(id,
                h.meter.name(), h.meterAt == Instant.MIN ? null : (Long) h.meterAt.toEpochMilli(),
                h.citizen.name(), h.citizenAt == Instant.MIN ? null : (Long) h.citizenAt.toEpochMilli())));
        return saved;
    }

    /** Every meter gets a fresh grace period, so our own downtime never looks like meters going silent. */
    public void restore(List<SavedHome> saved, Instant now) {
        homes.clear();
        for (SavedHome s : saved) {
            HomeState h = stateOf(s.id());
            if (h == null) {
                continue;
            }
            h.meter = Power.valueOf(s.meter());
            h.citizen = Power.valueOf(s.citizen());
            if (s.meterAt() != null) {
                h.meterAt = Instant.ofEpochMilli(s.meterAt());
                h.lastSeen = now;
            }
            if (s.citizenAt() != null) {
                h.citizenAt = Instant.ofEpochMilli(s.citizenAt());
            }
        }
    }
}
