package dev.battigul.core.grid;

/** Leaf of the grid tree. Only some homes have a smart meter. */
public record Home(String id, String transformerId, boolean metered, boolean disconnected) implements GridElement {

    @Override
    public int homeCount() {
        return 1;
    }
}
