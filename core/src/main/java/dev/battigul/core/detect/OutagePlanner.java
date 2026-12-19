package dev.battigul.core.detect;

import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Finds the highest failed node. Walks the tree from the top: once a node is dark, everything below it is explained
 * by that node, so no outage may stay open further down.
 *
 * <p>Pure function: same input, same decisions. It touches no clock and no database, which is why the tests are short.
 */
public final class OutagePlanner {

    private final DetectionSettings settings;

    public OutagePlanner(DetectionSettings settings) {
        this.settings = settings;
    }

    /**
     * @param verdicts     what the evidence says; nodes we know nothing about are missing
     * @param open         open outages under the root, by node id
     * @param lastRestored when an outage on a node last ended, by node id
     */
    public List<Decision> plan(GridNode root, Map<String, Verdict> verdicts, Map<String, OpenOutage> open,
                               Map<String, Instant> lastRestored, Instant now) {
        List<Decision> decisions = new ArrayList<>();
        walk(root, null, Instant.MIN, new Input(verdicts, open, lastRestored, now), decisions);
        return decisions;
    }

    private record Input(Map<String, Verdict> verdicts, Map<String, OpenOutage> open,
                         Map<String, Instant> lastRestored, Instant now) {
    }

    private void walk(GridNode node, String coveredBy, Instant quietUntil, Input in, List<Decision> out) {
        OpenOutage current = in.open.get(node.id());

        if (coveredBy != null) {
            if (current != null) {
                out.add(new Decision.Merge(node.id(), current.id(), coveredBy));
            }
            for (GridNode child : node.nodes()) {
                walk(child, coveredBy, quietUntil, in, out);
            }
            return;
        }

        Instant restored = in.lastRestored.get(node.id());
        if (restored != null) {
            quietUntil = later(quietUntil, restored.plus(settings.settle()));
        }
        boolean quiet = in.now.isBefore(quietUntil);
        boolean covers = current != null && !current.suspected();

        switch (in.verdicts.get(node.id())) {
            case null -> {
                // another detector judges this node
            }
            case DARK -> {
                if (current == null && !quiet) {
                    out.add(new Decision.Open(node.id(), false));
                    covers = true;
                } else if (current != null && current.suspected()) {
                    out.add(new Decision.Confirm(node.id(), current.id()));
                    covers = true;
                }
            }
            case SUSPECT -> {
                if (current == null && !quiet && node.kind() == NodeKind.TRANSFORMER) {
                    out.add(new Decision.Open(node.id(), true));
                }
            }
            case POWERED -> {
                if (current != null) {
                    out.add(current.suspected()
                            ? new Decision.Dismiss(node.id(), current.id())
                            : new Decision.Restore(node.id(), current.id()));
                    covers = false;
                    quietUntil = later(quietUntil, in.now.plus(settings.settle()));
                }
            }
            case NO_EVIDENCE -> {
                if (current != null && current.suspected()
                        && current.openedAt().plus(settings.suspectExpiry()).isBefore(in.now)) {
                    out.add(new Decision.Dismiss(node.id(), current.id()));
                }
            }
        }

        for (GridNode child : node.nodes()) {
            walk(child, covers ? node.id() : null, quietUntil, in, out);
        }
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }
}
