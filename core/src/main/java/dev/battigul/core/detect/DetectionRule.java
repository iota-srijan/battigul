package dev.battigul.core.detect;

/** Strategy pattern: one way to judge a transformer. New kinds of evidence become new rules, not new if-branches. */
@FunctionalInterface
public interface DetectionRule {

    Verdict judge(Evidence evidence);
}
