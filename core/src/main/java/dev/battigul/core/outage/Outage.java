package dev.battigul.core.outage;

import dev.battigul.core.grid.NodeKind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One power cut. All changes go through its methods, so the status, the timestamps and the recorded events can never
 * disagree. {@code version} is for optimistic locking when it is saved.
 */
public final class Outage {

    private final long id;
    private final String nodeId;
    private final NodeKind level;
    private final int homesAffected;
    private final long version;
    private OutageStatus status;
    private Instant openedAt;
    private Instant confirmedAt;
    private Instant restoredAt;
    private Instant closedAt;
    private String crewId;
    private Long parentOutageId;
    private final List<OutageEvent> events = new ArrayList<>();

    /** Rebuilds a saved outage. Records no event. */
    public Outage(long id, String nodeId, NodeKind level, int homesAffected, long version, OutageStatus status,
                  Instant openedAt, Instant confirmedAt, Instant restoredAt, Instant closedAt,
                  String crewId, Long parentOutageId) {
        this.id = id;
        this.nodeId = nodeId;
        this.level = level;
        this.homesAffected = homesAffected;
        this.version = version;
        this.status = status;
        this.openedAt = openedAt;
        this.confirmedAt = confirmedAt;
        this.restoredAt = restoredAt;
        this.closedAt = closedAt;
        this.crewId = crewId;
        this.parentOutageId = parentOutageId;
    }

    /** Factory method for a new outage. Every one starts as SUSPECTED. */
    public static Outage open(long id, String nodeId, NodeKind level, int homesAffected, Instant at) {
        Outage o = new Outage(id, nodeId, level, homesAffected, 0, OutageStatus.SUSPECTED, at,
                null, null, null, null, null);
        o.record(OutageEvent.Type.SUSPECTED, at);
        return o;
    }

    public void confirm(Instant at) {
        status = status.confirm();
        confirmedAt = at;
        record(OutageEvent.Type.CONFIRMED, at);
    }

    public void dismiss(Instant at) {
        status = status.dismiss();
        closedAt = at;
        record(OutageEvent.Type.DISMISSED, at);
    }

    public void assignCrew(String crew, Instant at) {
        status = status.assignCrew();
        crewId = crew;
        record(OutageEvent.Type.CREW_ASSIGNED, at);
    }

    public void restore(Instant at) {
        status = status.restore();
        restoredAt = at;
        record(OutageEvent.Type.RESTORED, at);
    }

    public void mergeInto(long parentId, Instant at) {
        status = status.merge();
        parentOutageId = parentId;
        closedAt = at;
        record(OutageEvent.Type.MERGED, at);
    }

    public void close(Instant at) {
        status = status.close();
        closedAt = at;
        record(OutageEvent.Type.CLOSED, at);
    }

    /** A merged child went dark before we noticed the parent, so the real start is the child's. */
    public void startedNoLaterThan(Instant at) {
        if (at.isBefore(openedAt)) {
            openedAt = at;
        }
    }

    private void record(OutageEvent.Type type, Instant at) {
        events.add(new OutageEvent(type, id, nodeId, level, status, at, homesAffected, crewId, parentOutageId));
    }

    /** Hands over the new events once; the caller stores them together with the outage. */
    public List<OutageEvent> drainEvents() {
        List<OutageEvent> drained = List.copyOf(events);
        events.clear();
        return drained;
    }

    public long id() {
        return id;
    }

    public String nodeId() {
        return nodeId;
    }

    public NodeKind level() {
        return level;
    }

    public int homesAffected() {
        return homesAffected;
    }

    public long version() {
        return version;
    }

    public OutageStatus status() {
        return status;
    }

    public Instant openedAt() {
        return openedAt;
    }

    public Instant confirmedAt() {
        return confirmedAt;
    }

    public Instant restoredAt() {
        return restoredAt;
    }

    public Instant closedAt() {
        return closedAt;
    }

    public String crewId() {
        return crewId;
    }

    public Long parentOutageId() {
        return parentOutageId;
    }
}
