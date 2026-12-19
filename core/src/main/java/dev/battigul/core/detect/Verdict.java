package dev.battigul.core.detect;

/**
 * What the evidence says about one node. POWERED and NO_EVIDENCE are different on purpose: silence never closes an
 * outage, only proof that power is back does.
 */
public enum Verdict { NO_EVIDENCE, POWERED, SUSPECT, DARK }
