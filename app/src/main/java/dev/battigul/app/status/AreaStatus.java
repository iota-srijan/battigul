package dev.battigul.app.status;

import dev.battigul.core.grid.NodeKind;

import java.time.Instant;

/**
 * What is the same for everyone on one transformer. This is the part that is cached.
 *
 * @param usualMinutes half of similar outages were over within this time (p50); null without enough history
 * @param slowMinutes  nine out of ten were over within this time (p90)
 */
public record AreaStatus(String transformerId, State state, Long outageId, String nodeId, NodeKind level, String outageStatus,
                         Integer homesAffected, Instant since, String crewId, Integer usualMinutes, Integer slowMinutes,
                         Instant lastRestoredAt) {

    public enum State { OK, CHECKING, OUTAGE }
}
