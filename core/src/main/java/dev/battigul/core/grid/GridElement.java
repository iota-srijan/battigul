package dev.battigul.core.grid;

/**
 * Composite pattern: a single home and a whole substation answer the same question.
 * Callers ask {@code homeCount()} without caring how big the element is.
 */
public interface GridElement {

    String id();

    int homeCount();
}
