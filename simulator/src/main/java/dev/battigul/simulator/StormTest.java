package dev.battigul.simulator;

import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.Home;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.simulator.Api.MeterSignal;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Many feeders fail at once and every meter sends its last message immediately. Measures how many signals per second
 * are accepted, and how long it takes until each failed feeder is a confirmed outage.
 */
final class StormTest {

    private static final int BATCH = 1000;

    private StormTest() {
    }

    static void run(Options options) throws Exception {
        Grid grid = options.city().build();
        Api api = new Api(options.servers());
        int senders = options.number("senders", 16);
        // Every third feeder, so no substation reaches the 60% that would turn its feeders into one bigger outage.
        List<GridNode> feeders = grid.ofKind(NodeKind.FEEDER);
        List<GridNode> failing = new ArrayList<>();
        for (int i = 0; i < feeders.size() && failing.size() < options.number("feeders", 20); i += 3) {
            failing.add(feeders.get(i));
        }

        List<Home> all = grid.homes().stream().filter(Home::metered).toList();
        long t = System.nanoTime();
        send(api, senders, signals(all, "HEARTBEAT"));
        double normal = all.size() / ((System.nanoTime() - t) / 1e9);
        System.out.printf("heartbeats: %d signals accepted, %.0f per second%n", all.size(), normal);

        // An outage left over from before would count as detected at once.
        for (int i = 0; i < 120 && !api.get("/api/outages/open").isEmpty(); i++) {
            Thread.sleep(500);
        }
        if (!api.get("/api/outages/open").isEmpty()) {
            throw new IllegalStateException("there are still open outages, the result would be wrong");
        }
        Thread.sleep(options.number("quiet", 12) * 1000L); // a place that just got power back is left alone for a while

        List<Home> dark = new ArrayList<>();
        failing.forEach(f -> f.forEachNode(n -> n.homes().stream().filter(Home::metered).forEach(dark::add)));
        Collections.shuffle(dark);
        Map<String, Long> confirmedAfter = new HashMap<>();
        long start = System.nanoTime();
        Thread watcher = Thread.ofVirtual().start(() -> {
            while (confirmedAfter.size() < failing.size() && System.nanoTime() - start < 120_000_000_000L) {
                try {
                    for (JsonNode o : api.get("/api/outages/open")) {
                        if (o.get("level").asString().equals("FEEDER") && !o.get("status").asString().equals("SUSPECTED")) {
                            confirmedAfter.putIfAbsent(o.get("nodeId").asString(), System.nanoTime() - start);
                        }
                    }
                    Thread.sleep(50);
                } catch (Exception e) {
                    return;
                }
            }
        });
        send(api, senders, signals(dark, "POWER_LOST"));
        double sendSeconds = (System.nanoTime() - start) / 1e9;
        watcher.join();
        System.out.printf("storm: %d signals from %d feeders accepted in %.2f s, %.0f per second%n",
                dark.size(), failing.size(), sendSeconds, dark.size() / sendSeconds);
        System.out.printf("confirmed outages: %d of %d, time from the first signal: %s%n", confirmedAfter.size(), failing.size(),
                Latencies.ofNanos(List.of(confirmedAfter.values().stream().mapToLong(Long::longValue).toArray())));
        Thread.sleep(2000);
        send(api, senders, signals(dark, "POWER_RESTORED"));
        System.out.println("power restored again");
    }

    private static List<MeterSignal> signals(List<Home> homes, String type) {
        Instant now = Instant.now();
        List<MeterSignal> result = new ArrayList<>(homes.size());
        for (Home h : homes) {
            result.add(new MeterSignal(type.charAt(0) + h.id() + now.toEpochMilli(), h.id(), type, now, 230));
        }
        return result;
    }

    private static void send(Api api, int senders, List<MeterSignal> signals) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(senders)) {
            List<Future<?>> pending = new ArrayList<>();
            for (int i = 0; i < signals.size(); i += BATCH) {
                List<MeterSignal> batch = signals.subList(i, Math.min(signals.size(), i + BATCH));
                pending.add(pool.submit(() -> {
                    api.sendSignals(batch);
                    return null;
                }));
            }
            for (Future<?> f : pending) {
                f.get();
            }
        }
    }
}
