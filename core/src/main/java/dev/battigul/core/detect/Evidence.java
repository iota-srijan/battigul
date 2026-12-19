package dev.battigul.core.detect;

/** Counts for one transformer at one moment. */
public record Evidence(int homes, int metered, int meterDark, int meterOn, int meterSilent,
                       int citizenDark, int citizenBack) {
}
