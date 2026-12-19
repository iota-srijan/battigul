package dev.battigul.core.detect;

/** Judges by smart meters. Meters report by themselves, so shares of all meters are meaningful. */
public record MeterRule(DetectionSettings settings) implements DetectionRule {

    private static final double SILENCE_NEEDS_DARK_SHARE = 0.3;
    private static final double SILENCE_TOTAL_SHARE = 0.8;

    @Override
    public Verdict judge(Evidence e) {
        if (e.metered() < settings.minMeters()) {
            return Verdict.NO_EVIDENCE;
        }
        double dark = (double) e.meterDark() / e.metered();
        double silent = (double) e.meterSilent() / e.metered();
        if (dark >= settings.darkShare()) {
            return Verdict.DARK;
        }
        // A silent meter may only have lost its network. It supports dark neighbours but proves nothing alone.
        if (dark >= SILENCE_NEEDS_DARK_SHARE && dark + silent >= SILENCE_TOTAL_SHARE) {
            return Verdict.DARK;
        }
        if (dark > settings.suspectShare()) {
            return Verdict.SUSPECT;
        }
        return (double) e.meterOn() / e.metered() >= settings.poweredShare() ? Verdict.POWERED : Verdict.NO_EVIDENCE;
    }
}
