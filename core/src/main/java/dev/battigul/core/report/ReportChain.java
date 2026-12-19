package dev.battigul.core.report;

import java.util.List;
import java.util.Optional;

/**
 * Chain of Responsibility: runs the checks in order and stops at the first one that has an answer.
 * Order matters: the rate limit first, and the duplicate check last because it remembers the report.
 */
public final class ReportChain {

    private final List<ReportCheck> checks;

    public ReportChain(List<ReportCheck> checks) {
        this.checks = List.copyOf(checks);
    }

    public ReportDecision decide(ReportRequest request) {
        for (ReportCheck check : checks) {
            Optional<ReportDecision> answer = check.check(request);
            if (answer.isPresent()) {
                return answer.get();
            }
        }
        return new ReportDecision(ReportDecision.Outcome.ACCEPTED, "Thanks, your report was recorded.");
    }
}
