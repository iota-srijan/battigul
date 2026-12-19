package dev.battigul.core.crew;

import java.time.Duration;
import java.time.Instant;

/** An outage waiting for a crew. */
public record Job(long outageId, String zoneId, double lat, double lon, int homes, Instant confirmedAt) {

    private static final double WAIT_MINUTES_TO_DOUBLE = 30;

    /** Bigger outages first, but the score grows with waiting time, so a small outage is never starved. */
    public double priority(Instant now) {
        double waitedMinutes = Math.max(0, Duration.between(confirmedAt, now).toSeconds() / 60.0);
        return homes * (1 + waitedMinutes / WAIT_MINUTES_TO_DOUBLE);
    }
}
