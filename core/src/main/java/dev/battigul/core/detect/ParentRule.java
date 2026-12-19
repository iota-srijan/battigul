package dev.battigul.core.detect;

import java.util.Collection;

/**
 * Judges a feeder by its transformers, or a substation by its feeders. Three separate failures at the same moment are
 * unlikely; one failure above them is likely.
 */
public final class ParentRule {

    private static final double DARK_SHARE = 0.6;
    private static final double POWERED_SHARE = 0.4;
    private static final int MIN_DARK = 2;

    private ParentRule() {
    }

    public static Verdict judge(Collection<Verdict> children) {
        long dark = children.stream().filter(v -> v == Verdict.DARK).count();
        long powered = children.stream().filter(v -> v == Verdict.POWERED).count();
        double total = children.size();
        if (dark >= MIN_DARK && dark / total >= DARK_SHARE) {
            return Verdict.DARK;
        }
        // The gap between 60% and 40% stops an outage from flapping open and shut around one threshold.
        if (powered / total >= POWERED_SHARE && dark / total <= 1 - DARK_SHARE) {
            return Verdict.POWERED;
        }
        boolean anySign = children.stream().anyMatch(v -> v == Verdict.DARK || v == Verdict.SUSPECT);
        return anySign ? Verdict.SUSPECT : Verdict.NO_EVIDENCE;
    }
}
