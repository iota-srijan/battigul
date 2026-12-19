package dev.battigul.core.outage;

import dev.battigul.core.grid.NodeKind;

import java.time.Instant;

/** Something that happened to an outage. Other parts of the system watch these instead of calling each other. */
public record OutageEvent(Type type, long outageId, String nodeId, NodeKind level, OutageStatus status, Instant at,
                          int homesAffected, String crewId, Long parentOutageId) {

    public enum Type { SUSPECTED, CONFIRMED, CREW_ASSIGNED, RESTORED, CLOSED, MERGED, DISMISSED }
}
