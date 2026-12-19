package dev.battigul.simulator;

import dev.battigul.core.grid.Home;
import dev.battigul.simulator.Api.MeterSignal;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Plays the city: meters send signals, people complain, crews repair. */
final class CitySimulator implements AutoCloseable {

    private record Planned(Instant sendAt, MeterSignal signal) implements Comparable<Planned> {
        @Override
        public int compareTo(Planned o) {
            return sendAt.compareTo(o.sendAt);
        }
    }

    private static final int BATCH = 1000;

    private final World world;
    private final Api api;
    private final Trouble trouble;
    private final Duration heartbeat;
    private final Duration repairTime;
    private final Random random = new Random();
    private final PriorityBlockingQueue<Planned> outgoing = new PriorityBlockingQueue<>();
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(8);
    private final Map<String, Instant> busySince = new HashMap<>();
    private final List<Home> meteredHomes;
    private int heartbeatCursor;

    /** @param repairTime how long a crew works on an outage; zero means nobody repairs anything */
    CitySimulator(World world, Api api, Trouble trouble, Duration heartbeat, Duration repairTime) {
        this.world = world;
        this.api = api;
        this.trouble = trouble;
        this.heartbeat = heartbeat;
        this.repairTime = repairTime;
        this.meteredHomes = world.grid().homes().stream().filter(Home::metered).toList();
    }

    void start() {
        every(Duration.ofMillis(50), this::sendDue);
        every(Duration.ofMillis(250), this::heartbeats);
        if (!repairTime.isZero()) {
            every(Duration.ofSeconds(1), this::crews);
        }
    }

    private void every(Duration period, ThrowingRunnable work) {
        timers.scheduleWithFixedDelay(() -> {
            try {
                work.run();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                System.out.println("simulator: " + e);
            }
        }, 0, period.toMillis(), TimeUnit.MILLISECONDS);
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    void cut(String nodeId) {
        List<Home> dark = world.breakNode(nodeId);
        System.out.printf("%s broke: %d homes went dark%n", nodeId, dark.size());
        for (Home h : dark) {
            if (h.metered()) {
                plan(h, "POWER_LOST", 0);
            }
            if (!h.disconnected() && random.nextDouble() < trouble.reporting()) {
                timers.schedule(() -> {
                    if (!world.hasPower(h)) {
                        api.report(h.id(), false);
                    }
                }, 2000 + random.nextInt(15_000), TimeUnit.MILLISECONDS);
            }
        }
    }

    void repair(String nodeId) {
        List<Home> back = world.repairNode(nodeId);
        System.out.printf("%s was repaired: %d homes have power again%n", nodeId, back.size());
        back.stream().filter(Home::metered).forEach(h -> plan(h, "POWER_RESTORED", 230));
    }

    private void plan(Home home, String type, int voltage) {
        // A meter that has power again can retry, so this message is lost far less often than the last one before dying.
        double lost = type.equals("POWER_RESTORED") ? trouble.lost() / 10 : trouble.lost();
        if (random.nextDouble() < lost) {
            return;
        }
        Instant now = Instant.now();
        Instant at = random.nextDouble() < trouble.badClock() ? now.plusSeconds(3600) : now;
        long delay = random.nextInt(2500) + (random.nextDouble() < trouble.late() ? random.nextInt(15_000) : 0);
        MeterSignal signal = new MeterSignal(UUID.randomUUID().toString().substring(0, 13), home.id(), type, at, voltage);
        outgoing.add(new Planned(now.plusMillis(delay), signal));
        if (random.nextDouble() < trouble.duplicate()) {
            outgoing.add(new Planned(now.plusMillis(delay + random.nextInt(5000)), signal));
        }
    }

    private void sendDue() throws InterruptedException {
        Instant now = Instant.now();
        while (true) {
            List<MeterSignal> batch = new ArrayList<>();
            while (batch.size() < BATCH && !outgoing.isEmpty() && !outgoing.peek().sendAt().isAfter(now)) {
                batch.add(outgoing.poll().signal());
            }
            if (batch.isEmpty()) {
                return;
            }
            api.sendSignals(batch);
        }
    }

    /** Spreads the heartbeats evenly over the interval. If every meter reported at 12:00 sharp, 11:59 would be idle. */
    private void heartbeats() throws InterruptedException {
        int perRound = (int) Math.ceil(meteredHomes.size() * 250.0 / heartbeat.toMillis());
        List<MeterSignal> batch = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < perRound; i++) {
            Home h = meteredHomes.get(heartbeatCursor++ % meteredHomes.size());
            if (world.hasPower(h)) {
                batch.add(new MeterSignal(UUID.randomUUID().toString().substring(0, 13), h.id(), "HEARTBEAT", now, 225 + random.nextInt(12)));
            }
        }
        if (!batch.isEmpty()) {
            api.sendSignals(batch);
        }
    }

    /** A crew repairs the piece it was sent to. If something else is broken too, those homes stay dark. */
    private void crews() throws Exception {
        for (JsonNode crew : api.get("/api/crews")) {
            String id = crew.get("id").asString();
            if (!crew.get("status").asString().equals("BUSY")) {
                busySince.remove(id);
                continue;
            }
            Instant since = busySince.computeIfAbsent(id, k -> Instant.now());
            if (since.plus(repairTime).isBefore(Instant.now())) {
                long outage = crew.get("outageId").asLong();
                for (JsonNode o : api.get("/api/outages/open")) {
                    if (o.get("id").asLong() == outage) {
                        repair(o.get("nodeId").asString());
                        api.completeJob(id);
                    }
                }
                busySince.remove(id);
            }
        }
    }

    World world() {
        return world;
    }

    @Override
    public void close() {
        timers.shutdownNow();
    }
}
