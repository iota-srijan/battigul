package dev.battigul.core.outage;

public class IllegalTransitionException extends RuntimeException {
    public IllegalTransitionException(OutageStatus from, String action) {
        super("cannot " + action + " an outage that is " + from);
    }
}
