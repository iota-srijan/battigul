package dev.battigul.core.report;

import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.Home;
import dev.battigul.core.report.ReportDecision.Outcome;
import dev.battigul.core.report.ReportRequest.Kind;

import java.time.Instant;
import java.util.Optional;

/**
 * The checks used for reports. The ones that need storage ask for it through a small interface, so this class does not
 * know whether the answer comes from Redis, PostgreSQL or a test.
 */
public final class Checks {

    /** True while the client is under its limit. */
    @FunctionalInterface
    public interface RateLimiter {
        boolean allow(String clientKey);
    }

    /** True the first time a home sends this kind of report within the window. */
    @FunctionalInterface
    public interface FirstTime {
        boolean isFirst(String homeId, Kind kind, Instant at);
    }

    /** End of the planned work affecting this home right now, if any. */
    @FunctionalInterface
    public interface PlannedWork {
        Optional<Instant> endsAt(String homeId, Instant at);
    }

    private Checks() {
    }

    public static ReportCheck rateLimit(RateLimiter limiter) {
        return r -> limiter.allow(r.clientKey()) ? Optional.empty()
                : stop(Outcome.RATE_LIMITED, "Too many reports from you. Please wait a minute.");
    }

    public static ReportCheck knownHome(Grid grid) {
        return r -> grid.home(r.homeId()).isPresent() ? Optional.empty()
                : stop(Outcome.UNKNOWN_HOME, "We do not know the home " + r.homeId() + ".");
    }

    public static ReportCheck connected(Grid grid) {
        return r -> grid.home(r.homeId()).filter(Home::disconnected).isEmpty() ? Optional.empty()
                : stop(Outcome.DISCONNECTED,
                "This connection is switched off because of an unpaid bill. It is not a power cut.");
    }

    public static ReportCheck plannedWork(PlannedWork plannedWork) {
        return r -> r.kind() == Kind.POWER_BACK ? Optional.empty()
                : plannedWork.endsAt(r.homeId(), r.at())
                .map(end -> new ReportDecision(Outcome.PLANNED_WORK, "Planned work in your area until " + end + "."));
    }

    public static ReportCheck notDuplicate(FirstTime firstTime) {
        return r -> firstTime.isFirst(r.homeId(), r.kind(), r.at()) ? Optional.empty()
                : stop(Outcome.DUPLICATE, "We already have your report.");
    }

    private static Optional<ReportDecision> stop(Outcome outcome, String message) {
        return Optional.of(new ReportDecision(outcome, message));
    }
}
