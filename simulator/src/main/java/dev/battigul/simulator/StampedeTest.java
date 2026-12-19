package dev.battigul.simulator;

import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.Home;
import dev.battigul.core.grid.NodeKind;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A whole dark neighbourhood refreshes the status page. Run it against the app in each cache mode and compare how
 * often PostgreSQL had to work out the same answer.
 */
final class StampedeTest {

    private StampedeTest() {
    }

    static void run(Options options) throws Exception {
        int visitors = options.number("visitors", 500);
        int seconds = options.number("seconds", 20);
        int thinkMillis = options.number("think", 100);
        Grid grid = options.city().build();
        GridNode feeder = grid.ofKind(NodeKind.FEEDER).getFirst();
        List<Home> homes = new ArrayList<>();
        feeder.forEachNode(n -> homes.addAll(n.homes()));
        Api api = new Api(options.servers());
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

        double loadsBefore = loads(api);
        AtomicLong failures = new AtomicLong();
        List<long[]> latencies = Collections.synchronizedList(new ArrayList<>());
        long start = System.nanoTime();
        long end = start + seconds * 1_000_000_000L;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> all = new ArrayList<>();
            for (int v = 0; v < visitors; v++) {
                Home home = homes.get(v % homes.size());
                String server = options.servers().get(v % options.servers().size());
                HttpRequest request = HttpRequest.newBuilder(URI.create(server + "/api/homes/" + home.id() + "/status"))
                        .timeout(Duration.ofSeconds(30)).build();
                all.add(pool.submit(() -> {
                    List<Long> mine = new ArrayList<>();
                    while (System.nanoTime() < end) {
                        long t0 = System.nanoTime();
                        try {
                            if (http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode() != 200) {
                                failures.incrementAndGet();
                            }
                        } catch (java.io.IOException e) {
                            failures.incrementAndGet();
                        }
                        mine.add(System.nanoTime() - t0);
                        Thread.sleep(ThreadLocalRandom.current().nextInt(thinkMillis * 2 + 1));
                    }
                    latencies.add(mine.stream().mapToLong(Long::longValue).toArray());
                    return null;
                }));
            }
            for (Future<?> f : all) {
                f.get();
            }
        }
        double took = (System.nanoTime() - start) / 1e9;
        Latencies l = Latencies.ofNanos(latencies);
        System.out.printf("%d visitors, %.0f s: %d requests (%.0f per second), %d failed%n", visitors, took, l.count(), l.count() / took, failures.get());
        System.out.println("latency: " + l);
        System.out.printf("status worked out in PostgreSQL: %.0f times%n", loads(api) - loadsBefore);
    }

    private static double loads(Api api) throws Exception {
        JsonNode metric = api.get("/actuator/metrics/battigul.status.loads");
        return metric.get("measurements").get(0).get("value").asDouble();
    }
}
