package dev.battigul.simulator;

import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.Home;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** The truth: which pieces of equipment are really broken. BattiGul never sees this; it only gets messages. */
final class World {

    private final Grid grid;
    private final Set<String> broken = new TreeSet<>();

    World(Grid grid) {
        this.grid = grid;
    }

    Grid grid() {
        return grid;
    }

    synchronized boolean hasPower(Home home) {
        return grid.transformerOf(home).pathToRoot().stream().noneMatch(n -> broken.contains(n.id()));
    }

    /** Returns the homes that lost power just now. Homes that were already dark are not in the list. */
    synchronized List<Home> breakNode(String nodeId) {
        List<Home> before = homesUnder(nodeId).stream().filter(this::hasPower).toList();
        broken.add(nodeId);
        return before;
    }

    /** Returns the homes that got power back just now. Homes with another broken piece above them stay dark. */
    synchronized List<Home> repairNode(String nodeId) {
        if (!broken.remove(nodeId)) {
            return List.of();
        }
        return homesUnder(nodeId).stream().filter(this::hasPower).toList();
    }

    synchronized List<String> broken() {
        return List.copyOf(broken);
    }

    private List<Home> homesUnder(String nodeId) {
        List<Home> homes = new ArrayList<>();
        grid.requireNode(nodeId).forEachNode((GridNode n) -> homes.addAll(n.homes()));
        return homes;
    }
}
