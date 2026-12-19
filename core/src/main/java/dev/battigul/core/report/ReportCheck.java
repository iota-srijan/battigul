package dev.battigul.core.report;

import java.util.Optional;

/** One link of the chain. Returns an answer to stop the chain, or empty to let the next check look. */
@FunctionalInterface
public interface ReportCheck {

    Optional<ReportDecision> check(ReportRequest request);
}
