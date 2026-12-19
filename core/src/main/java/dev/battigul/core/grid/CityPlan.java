package dev.battigul.core.grid;

/**
 * Lays out a made-up city. Ids show the path, e.g. {@code S1-F2-T3-H07}. The same plan always gives the same city,
 * so the app and the simulator agree without talking to each other.
 */
public record CityPlan(int substations, int feeders, int transformers, int homes, int meteredPercent) {

    public static final CityPlan DEMO = new CityPlan(2, 5, 5, 50, 80);

    public Grid build() {
        Grid.Builder b = Grid.builder();
        for (int s = 1; s <= substations; s++) {
            String sid = "S" + s;
            double slat = 21.20 + 0.08 * ((s - 1) / 4);
            double slon = 81.60 + 0.08 * ((s - 1) % 4);
            b.node(sid, NodeKind.SUBSTATION, null, slat, slon);
            for (int f = 1; f <= feeders; f++) {
                String fid = sid + "-F" + f;
                double angle = 2 * Math.PI * f / feeders;
                double flat = slat + 0.015 * Math.sin(angle);
                double flon = slon + 0.015 * Math.cos(angle);
                b.node(fid, NodeKind.FEEDER, sid, flat, flon);
                for (int t = 1; t <= transformers; t++) {
                    String tid = fid + "-T" + t;
                    b.node(tid, NodeKind.TRANSFORMER, fid,
                            flat + 0.002 * t * Math.sin(angle), flon + 0.002 * t * Math.cos(angle));
                    for (int h = 1; h <= homes; h++) {
                        boolean metered = (h * 37) % 100 < meteredPercent;
                        boolean disconnected = h == homes && t == 1;
                        b.home(new Home(tid + String.format("-H%02d", h), tid, metered, disconnected));
                    }
                }
            }
        }
        return b.build();
    }

    public int totalHomes() {
        return substations * feeders * transformers * homes;
    }
}
