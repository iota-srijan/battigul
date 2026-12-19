package dev.battigul.core.grid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Composite of the grid tree: a substation, feeder or transformer, and everything fed by it. */
public final class GridNode implements GridElement {

    private final String id;
    private final NodeKind kind;
    private final GridNode parent;
    private final double lat;
    private final double lon;
    private final List<GridNode> nodes = new ArrayList<>();
    private final List<Home> homes = new ArrayList<>();

    GridNode(String id, NodeKind kind, GridNode parent, double lat, double lon) {
        this.id = id;
        this.kind = kind;
        this.parent = parent;
        this.lat = lat;
        this.lon = lon;
        if (parent != null) {
            parent.nodes.add(this);
        }
    }

    void add(Home home) {
        homes.add(home);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public int homeCount() {
        int below = 0;
        for (GridElement child : nodes) {
            below += child.homeCount();
        }
        return below + homes.size();
    }

    public NodeKind kind() {
        return kind;
    }

    /** Null for a substation. */
    public GridNode parent() {
        return parent;
    }

    public double lat() {
        return lat;
    }

    public double lon() {
        return lon;
    }

    /** Child nodes. Empty for a transformer, whose children are homes. */
    public List<GridNode> nodes() {
        return Collections.unmodifiableList(nodes);
    }

    /** Homes directly under this node. Empty unless this is a transformer. */
    public List<Home> homes() {
        return Collections.unmodifiableList(homes);
    }

    /** This node first, then its parents up to the substation. */
    public List<GridNode> pathToRoot() {
        List<GridNode> path = new ArrayList<>(3);
        for (GridNode n = this; n != null; n = n.parent) {
            path.add(n);
        }
        return path;
    }

    /** The node of the given kind on the way up, or this node itself. */
    public GridNode ancestor(NodeKind wanted) {
        return pathToRoot().stream().filter(n -> n.kind == wanted).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(id + " has no " + wanted + " above it"));
    }

    /** True for this node itself and for every node above it. */
    public boolean isUnder(String nodeId) {
        return pathToRoot().stream().anyMatch(n -> n.id.equals(nodeId));
    }

    /** Visits this node and every node below it. */
    public void forEachNode(Consumer<GridNode> visitor) {
        visitor.accept(this);
        for (GridNode child : nodes) {
            child.forEachNode(visitor);
        }
    }

    /** Nodes of one kind in this part of the tree, this node included. */
    public List<GridNode> all(NodeKind wanted) {
        List<GridNode> found = new ArrayList<>();
        forEachNode(n -> {
            if (n.kind == wanted) {
                found.add(n);
            }
        });
        return found;
    }

    @Override
    public String toString() {
        return kind + " " + id;
    }
}
