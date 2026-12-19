package dev.battigul.core.signal;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * One fact about power at one place.
 *
 * @param occurredAt event time: when it happened, by the sender's clock
 * @param receivedAt when our server got it
 * @param voltage    added in version 2 of the format; null from older meters
 */
public record Signal(String eventId, SignalType type, String targetId, Instant occurredAt, Instant receivedAt,
                     Integer voltage) {

    private static final Duration CLOCK_TOLERANCE = Duration.ofSeconds(5);

    public Signal {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(receivedAt, "receivedAt");
    }

    /**
     * Event time we can trust. A meter whose clock runs ahead would otherwise win every "latest event" comparison
     * for hours, so a time in the future is replaced by the time we received it.
     */
    public Instant effectiveTime() {
        return occurredAt.isAfter(receivedAt.plus(CLOCK_TOLERANCE)) ? receivedAt : occurredAt;
    }
}
