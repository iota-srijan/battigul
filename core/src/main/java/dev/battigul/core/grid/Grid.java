package dev.battigul.core.grid;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The whole city. Built once by {@link Builder} and read-only afterwards, so every thread can share it. */
public final class Grid {

    private final Map<String, GridNode> nodes;
    private final Map<String, Home> homes;

    private Grid(Map<String, GridNode> nodes, Map<String, Home> homes) {
        this.nodes = Collections.unmodifiableMap(nodes);
        this.homes = Collections.unmodifiableMap(homes);
    }

    public Optional<GridNode> node(String id) {
        return Optional.ofNullable(nodes.get(id));
    }

    public GridNode requireNode(String id) {
        return node(id).orElseThrow(() -> new IllegalArgumentException("unknown grid node " + id));
    }

    public Optional<Home> home(String id) {
        return Optional.ofNullable(homes.get(id));
    }

    public GridNode transformerOf(Home home) {
        return requireNode(home.transformerId());
    }

    public Collection<GridNode> nodes() {
        return nodes.values();
    }

    public Collection<Home> homes() {
        return homes.values();
    }

    public List<GridNode> ofKind(NodeKind kind) {
        return nodes.values().stream().filter(n -> n.kind() == kind).toList();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Builder pattern: the tree can only be changed here, and parents must be added before children. */
    public static final class Builder {

        private final Map<String, GridNode> nodes = new LinkedHashMap<>();
        private final Map<String, Home> homes = new LinkedHashMap<>();

        public Builder node(String id, NodeKind kind, String parentId, double lat, double lon) {
            if (nodes.containsKey(id)) {
                throw new IllegalArgumentException("duplicate node " + id);
            }
            GridNode parent = null;
            if (kind != NodeKind.SUBSTATION) {
                parent = nodes.get(parentId);
                if (parent == null || parent.kind().ordinal() != kind.ordinal() - 1) {
                    throw new IllegalArgumentException(kind + " " + id + " needs a parent one level above, got " + parentId);
                }
            }
            nodes.put(id, new GridNode(id, kind, parent, lat, lon));
            return this;
        }

        public Builder home(Home home) {
            GridNode transformer = nodes.get(home.transformerId());
            if (transformer == null || transformer.kind() != NodeKind.TRANSFORMER) {
                throw new IllegalArgumentException("home " + home.id() + " needs a transformer, got " + home.transformerId());
            }
            if (homes.putIfAbsent(home.id(), home) != null) {
                throw new IllegalArgumentException("duplicate home " + home.id());
            }
            transformer.add(home);
            return this;
        }

        public Grid build() {
            return new Grid(new LinkedHashMap<>(nodes), new LinkedHashMap<>(homes));
        }
    }
}
