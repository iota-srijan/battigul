package dev.battigul.app.outage;

import dev.battigul.app.config.AfterCommit;
import dev.battigul.app.dispatch.CrewLocator;
import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.kafka.EventPublisher.Message;
import dev.battigul.app.kafka.Topics;
import dev.battigul.core.detect.Decision;
import dev.battigul.core.detect.DetectionSettings;
import dev.battigul.core.detect.OpenOutage;
import dev.battigul.core.detect.OutagePlanner;
import dev.battigul.core.detect.ParentRule;
import dev.battigul.core.detect.Verdict;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.outage.Outage;
import dev.battigul.core.outage.OutageEvent;
import dev.battigul.core.outage.OutageStatus;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The only code that changes outages. Every method follows the same steps in one transaction: lock the substation,
 * check the fencing token, change the objects, save them with their history and their outgoing messages.
 */
@Service
public class OutageService {

    /** Who is asking. A job that can move between servers must show its fencing token. */
    public record Ownership(String resource, long token) {
    }

    private final Grid grid;
    private final OutagePlanner planner;
    private final DetectionSettings settings;
    private final OutageRepository outages;
    private final FenceService fence;
    private final Outbox outbox;
    private final EventPublisher publisher;
    private final CrewLocator crewLocator;
    private final JdbcTemplate db;
    private final JsonMapper json;
    private final Clock clock;

    OutageService(Grid grid, OutagePlanner planner, DetectionSettings settings, OutageRepository outages, FenceService fence,
                  Outbox outbox, EventPublisher publisher, CrewLocator crewLocator, JdbcTemplate db, JsonMapper json, Clock clock) {
        this.grid = grid;
        this.planner = planner;
        this.settings = settings;
        this.outages = outages;
        this.fence = fence;
        this.outbox = outbox;
        this.publisher = publisher;
        this.crewLocator = crewLocator;
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Turns the verdicts for one feeder into changes to outages.
     *
     * @return true while an outage on this feeder, below it or above it is open
     */
    @Transactional
    public boolean applyVerdicts(Ownership owner, GridNode feeder, Map<String, Verdict> verdicts) {
        GridNode substation = feeder.parent();
        outages.lockSubstation(substation.id());
        fence.check(owner.resource(), owner.token());

        Map<String, Verdict> all = new HashMap<>(verdicts);
        all.put(substation.id(), judgeSubstation(feeder, verdicts.get(feeder.id())));

        Instant now = clock.instant();
        Map<String, Outage> byNode = new HashMap<>();
        Map<String, OpenOutage> open = new HashMap<>();
        for (Outage o : outages.openUnder(substation.id())) {
            byNode.put(o.nodeId(), o);
            open.put(o.nodeId(), new OpenOutage(o.id(), o.nodeId(), o.confirmedAt() == null, o.openedAt()));
        }
        Map<String, Instant> restored = outages.restoredSince(substation.id(), now.minus(settings.settle()));

        List<Decision> decisions = planner.plan(substation, all, open, restored, now);
        carryOut(decisions, byNode, substation, now);

        return byNode.values().stream().filter(o -> o.status().isOpen()).map(o -> grid.requireNode(o.nodeId()))
                .anyMatch(n -> n.isUnder(feeder.id()) || feeder.isUnder(n.id()));
    }

    private Verdict judgeSubstation(GridNode feeder, Verdict feederVerdict) {
        String substationId = feeder.parent().id();
        db.update("""
                INSERT INTO feeder_verdict (feeder_id, substation_id, verdict) VALUES (?, ?, ?)
                ON CONFLICT (feeder_id) DO UPDATE SET verdict = excluded.verdict
                WHERE feeder_verdict.verdict <> excluded.verdict""", feeder.id(), substationId, feederVerdict.name());
        Map<String, Verdict> known = new HashMap<>();
        db.query("SELECT feeder_id, verdict FROM feeder_verdict WHERE substation_id = ?", rs -> {
            known.put(rs.getString("feeder_id"), Verdict.valueOf(rs.getString("verdict")));
        }, substationId);
        return ParentRule.judge(feeder.parent().nodes().stream()
                .map(f -> known.getOrDefault(f.id(), Verdict.NO_EVIDENCE)).toList());
    }

    private void carryOut(List<Decision> decisions, Map<String, Outage> byNode, GridNode substation, Instant now) {
        List<Outage> opened = new ArrayList<>();
        Map<Long, Outage> changed = new LinkedHashMap<>();
        for (Decision decision : decisions) {
            switch (decision) {
                case Decision.Open d -> {
                    GridNode node = grid.requireNode(d.nodeId());
                    Outage o = Outage.open(outages.nextId(), node.id(), node.kind(), node.homeCount(), now);
                    if (!d.suspected()) {
                        o.confirm(now);
                    }
                    byNode.put(node.id(), o);
                    opened.add(o);
                }
                case Decision.Confirm d -> change(byNode, d, changed).confirm(now);
                case Decision.Dismiss d -> change(byNode, d, changed).dismiss(now);
                case Decision.Restore d -> change(byNode, d, changed).restore(now);
                case Decision.Merge d -> {
                    Outage child = change(byNode, d, changed);
                    Outage parent = byNode.get(d.intoNodeId());
                    child.mergeInto(parent.id(), now);
                    if (child.openedAt().isBefore(parent.openedAt())) {
                        parent.startedNoLaterThan(child.openedAt());
                        if (!opened.contains(parent)) {
                            changed.put(parent.id(), parent);
                        }
                    }
                }
            }
        }
        opened.forEach(o -> outages.insert(o, substation.id()));
        changed.values().forEach(outages::update);
        List<Outage> touched = new ArrayList<>(opened);
        touched.addAll(changed.values());
        finish(touched, substation.id());
    }

    private static Outage change(Map<String, Outage> byNode, Decision d, Map<Long, Outage> changed) {
        Outage o = byNode.get(d.nodeId());
        changed.put(o.id(), o);
        return o;
    }

    /** Sends a free crew. Returns false when the outage or the crew is no longer available; then nothing changes. */
    @Transactional
    public boolean assignCrew(Ownership owner, long outageId, String substationId, String crewId) {
        outages.lockSubstation(substationId);
        fence.check(owner.resource(), owner.token());
        Outage o = outages.find(outageId).orElseThrow();
        if (o.status() != OutageStatus.CONFIRMED) {
            return false;
        }
        // Compare-and-set: of two servers claiming the same crew, the database lets exactly one change the row.
        int claimed = db.update("UPDATE crew SET status = 'BUSY', outage_id = ? WHERE id = ? AND status = 'AVAILABLE'", outageId, crewId);
        if (claimed == 0) {
            return false;
        }
        o.assignCrew(crewId, clock.instant());
        outages.update(o);
        finish(List.of(o), substationId);
        AfterCommit.run(() -> crewLocator.remove(crewId));
        return true;
    }

    /** The crew says it is repaired. The crew is free again, and detection forgets complaints from before. */
    @Transactional
    public void completeJob(long outageId) {
        String nodeId = outages.find(outageId).orElseThrow(() -> new IllegalArgumentException("no outage " + outageId)).nodeId();
        GridNode node = grid.requireNode(nodeId);
        String substationId = node.ancestor(NodeKind.SUBSTATION).id();
        outages.lockSubstation(substationId);
        Outage o = outages.find(outageId).orElseThrow(); // read again: it may have changed while we waited for the lock
        Instant now = clock.instant();
        o.restore(now);
        outages.update(o);
        finish(List.of(o), substationId);

        List<GridNode> feeders = node.kind() == NodeKind.SUBSTATION ? node.nodes() : List.of(node.ancestor(NodeKind.FEEDER));
        outbox.add(feeders.stream().map(f -> publisher.signalMessage(f.id(),
                new Signal(UUID.randomUUID().toString(), SignalType.CREW_FIXED, nodeId, now, now, null))).toList());
    }

    /** Files away outages that ended a while ago. */
    @Transactional
    public void close(Ownership owner, long outageId, String substationId) {
        outages.lockSubstation(substationId);
        fence.check(owner.resource(), owner.token());
        Outage o = outages.find(outageId).orElseThrow();
        o.close(clock.instant());
        outages.update(o);
        finish(List.of(o), substationId);
    }

    /** Saves history and outgoing messages, and frees crews whose outage is over. Same transaction as the change. */
    private void finish(Collection<Outage> touched, String substationId) {
        List<OutageEvent> events = new ArrayList<>();
        for (Outage o : touched) {
            events.addAll(o.drainEvents());
            if (!o.status().isOpen() && o.crewId() != null) {
                List<String> freed = db.queryForList(
                        "UPDATE crew SET status = 'AVAILABLE', outage_id = NULL WHERE outage_id = ? RETURNING id", String.class, o.id());
                freed.forEach(id -> AfterCommit.run(() -> crewLocator.add(id)));
            }
        }
        db.batchUpdate("INSERT INTO outage_event (outage_id, type, at, crew_id) VALUES (?, ?, ?, ?)", events, 500, (ps, e) -> {
            ps.setLong(1, e.outageId());
            ps.setString(2, e.type().name());
            ps.setTimestamp(3, Timestamp.from(e.at()));
            ps.setString(4, e.crewId());
        });
        outbox.add(events.stream().map(e -> new Message(Topics.OUTAGE_EVENTS, null, substationId, json.writeValueAsBytes(e))).toList());
    }
}
