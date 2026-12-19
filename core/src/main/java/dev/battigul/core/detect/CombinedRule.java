package dev.battigul.core.detect;

/** Trusts meters first and uses people to fill the gaps. */
public record CombinedRule(DetectionRule meters, DetectionRule citizens) implements DetectionRule {

    public static CombinedRule of(DetectionSettings settings) {
        return new CombinedRule(new MeterRule(settings), new CitizenRule(settings));
    }

    @Override
    public Verdict judge(Evidence e) {
        Verdict byPeople = citizens.judge(e);
        return switch (meters.judge(e)) {
            case DARK -> Verdict.DARK;
            case SUSPECT -> byPeople == Verdict.DARK ? Verdict.DARK : Verdict.SUSPECT;
            case POWERED -> byPeople == Verdict.DARK ? Verdict.SUSPECT : Verdict.POWERED; // they disagree: look closer
            case NO_EVIDENCE -> byPeople;
        };
    }
}
