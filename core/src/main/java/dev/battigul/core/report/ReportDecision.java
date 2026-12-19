package dev.battigul.core.report;

/** The answer to a person's report. Only ACCEPTED becomes evidence for detection. */
public record ReportDecision(Outcome outcome, String message) {

    public enum Outcome { ACCEPTED, DUPLICATE, RATE_LIMITED, UNKNOWN_HOME, DISCONNECTED, PLANNED_WORK }

    public boolean accepted() {
        return outcome == Outcome.ACCEPTED;
    }
}
