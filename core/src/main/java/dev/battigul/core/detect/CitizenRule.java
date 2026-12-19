package dev.battigul.core.detect;

/** Judges by people. Most people never report, so this counts heads instead of shares. */
public record CitizenRule(DetectionSettings settings) implements DetectionRule {

    @Override
    public Verdict judge(Evidence e) {
        if (e.citizenBack() >= settings.citizensToSuspect() && e.citizenBack() > e.citizenDark()) {
            return Verdict.POWERED;
        }
        if (e.citizenDark() >= settings.citizensToConfirm()) {
            return Verdict.DARK;
        }
        return e.citizenDark() >= settings.citizensToSuspect() ? Verdict.SUSPECT : Verdict.NO_EVIDENCE;
    }
}
