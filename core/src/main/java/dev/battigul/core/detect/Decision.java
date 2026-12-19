package dev.battigul.core.detect;

/** What should happen to outages. The planner only decides; the caller carries it out in one transaction. */
public sealed interface Decision {

    String nodeId();

    record Open(String nodeId, boolean suspected) implements Decision {
    }

    record Confirm(String nodeId, long outageId) implements Decision {
    }

    record Restore(String nodeId, long outageId) implements Decision {
    }

    record Dismiss(String nodeId, long outageId) implements Decision {
    }

    /** The outage turned out to be part of a bigger one at {@code intoNodeId}. */
    record Merge(String nodeId, long outageId, String intoNodeId) implements Decision {
    }
}
