package dev.battigul.simulator;

import dev.battigul.core.grid.CityPlan;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads --name=value arguments. */
final class Options {

    private final Map<String, String> values = new HashMap<>();

    Options(String[] args) {
        for (String arg : args) {
            if (arg.startsWith("--") && arg.contains("=")) {
                values.put(arg.substring(2, arg.indexOf('=')), arg.substring(arg.indexOf('=') + 1));
            }
        }
    }

    String text(String name, String fallback) {
        return values.getOrDefault(name, fallback);
    }

    int number(String name, int fallback) {
        return Integer.parseInt(text(name, "" + fallback));
    }

    List<String> servers() {
        return Arrays.asList(text("apps", "http://localhost:8080").split(","));
    }

    /** substations x feeders x transformers x homes x metered percent. Must match the city the app created. */
    CityPlan city() {
        int[] n = Arrays.stream(text("city", "2x5x5x50x80").split("x")).mapToInt(Integer::parseInt).toArray();
        return new CityPlan(n[0], n[1], n[2], n[3], n[4]);
    }
}
