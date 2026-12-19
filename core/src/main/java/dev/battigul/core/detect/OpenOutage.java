package dev.battigul.core.detect;

import java.time.Instant;

/** The little the planner needs to know about an outage that is still open. */
public record OpenOutage(long id, String nodeId, boolean suspected, Instant openedAt) {
}
