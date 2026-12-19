package dev.battigul.simulator;

/**
 * How badly the messages behave. Shares are between 0 and 1.
 *
 * @param lost      never arrives
 * @param duplicate arrives twice
 * @param late      arrives up to 15 seconds later than the others
 * @param badClock  the meter's clock is an hour ahead
 * @param reporting share of homes where a person also reports the cut
 */
record Trouble(double lost, double duplicate, double late, double badClock, double reporting) {

    static final Trouble REALISTIC = new Trouble(0.15, 0.10, 0.05, 0.01, 0.04);
    static final Trouble NONE = new Trouble(0, 0, 0, 0, 0);
}
