package dev.battigul.core.report;

import java.time.Instant;

/** @param clientKey who is sending, for rate limiting (an IP address or device id) */
public record ReportRequest(String homeId, Kind kind, String clientKey, Instant at) {

    public enum Kind { NO_POWER, POWER_BACK }
}
