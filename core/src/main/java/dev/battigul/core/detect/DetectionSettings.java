package dev.battigul.core.detect;

import java.time.Duration;

/**
 * Every threshold in one place. None is 100%, because last messages get lost and meters break.
 *
 * @param citizenWindow how long one person's report counts as evidence
 * @param silentAfter   a meter that has not been heard from for this long counts as silent
 * @param settle        after a repair, wait this long before opening a new outage below it: homes come back one by one
 * @param suspectExpiry drop a suspected outage when no evidence is left after this long
 */
public record DetectionSettings(double darkShare, double suspectShare, double poweredShare, int minMeters,
                                int citizensToConfirm, int citizensToSuspect,
                                Duration citizenWindow, Duration silentAfter, Duration settle, Duration suspectExpiry) {

    public static DetectionSettings defaults() {
        return withTimes(Duration.ofMinutes(10), Duration.ofMinutes(35), Duration.ofSeconds(60), Duration.ofMinutes(10));
    }

    public static DetectionSettings withTimes(Duration citizenWindow, Duration silentAfter, Duration settle,
                                              Duration suspectExpiry) {
        return new DetectionSettings(0.6, 0.2, 0.5, 3, 5, 2, citizenWindow, silentAfter, settle, suspectExpiry);
    }
}
