package dev.battigul.app;

import dev.battigul.app.kafka.Topics;
import dev.battigul.core.grid.CityPlan;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.Home;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static dev.battigul.core.signal.SignalType.HEARTBEAT;
import static dev.battigul.core.signal.SignalType.POWER_LOST;
import static dev.battigul.core.signal.SignalType.POWER_RESTORED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two real servers against real PostgreSQL, Kafka and Redis. Each test uses its own substation, so they do not disturb
 * each other. The ones that kill things come last.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PowerCutEndToEndTest {

    static final CityPlan PLAN = new CityPlan(9, 5, 4, 20, 80);
    static final Grid CITY = PLAN.build();

    static TestInfra infra;
    static JdbcTemplate db;
    static AppProcess a;
    static AppProcess b;

    @BeforeAll
    static void start() throws Exception {
        Awaitility.setDefaultTimeout(Duration.ofSeconds(40));
        Awaitility.setDefaultPollInterval(Duration.ofMillis(100));
        infra = TestInfra.start(29092);
        db = new JdbcTemplate(new DriverManagerDataSource(infra.postgres.jdbcUrl(), "postgres", ""));
        a = server("a", 28081);
        b = server("b", 28082);
    }

    @AfterAll
    static void stop() throws Exception {
        a.kill();
        b.kill();
        infra.close();
    }

    static AppProcess server(String name, int port) throws Exception {
        List<String> args = new ArrayList<>(infra.appArgs());
        args.addAll(List.of("--battigul.city.substations=" + PLAN.substations(), "--battigul.city.feeders=" + PLAN.feeders(),
                "--battigul.city.transformers=" + PLAN.transformers(), "--battigul.city.homes=" + PLAN.homes()));
        return AppProcess.start(name, port, args);
    }

    static List<Home> homes(String nodeId) {
        List<Home> homes = new ArrayList<>();
        CITY.requireNode(nodeId).forEachNode(n -> homes.addAll(n.homes()));
        return homes;
    }

    /** Node and status of every open outage below a node, e.g. "S1-F1 CONFIRMED". */
    static List<String> open(String under) {
        return db.queryForList("""
                SELECT node_id || ' ' || status FROM outage
                WHERE (node_id = ? OR node_id LIKE ? || '-%') AND status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED')
                ORDER BY node_id""", String.class, under, under);
    }

    static void awaitOpen(String under, String... expected) {
        Awaitility.await().untilAsserted(() -> assertThat(open(under)).containsExactly(expected));
    }

    static int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    @Test
    @Order(1)
    void oneFeederFailureGivesOneOutageOneCrewAndOneMessagePerHome() throws Exception {
        Instant now = Instant.now();
        List<Home> dark = homes("S1-F1");
        a.signals(HEARTBEAT, homes("S1"), now.minusSeconds(60));

        List<Home> messy = new ArrayList<>(dark);
        messy.addAll(dark.subList(0, 30));                        // duplicates
        Collections.shuffle(messy, new Random(1));
        messy.removeIf(h -> Math.floorMod(h.id().hashCode(), 6) == 0); // about one in six never arrives
        for (int i = 0; i < messy.size(); i += 10) {
            (i % 20 == 0 ? a : b).signals(POWER_LOST, messy.subList(i, Math.min(messy.size(), i + 10)), now);
        }
        a.signals(HEARTBEAT, dark, now.minusSeconds(30));         // late: from before the cut

        awaitOpen("S1", "S1-F1 CREW_ASSIGNED");
        assertThat(count("SELECT count(*) FROM crew WHERE outage_id IS NOT NULL AND zone_id = 'S1'")).isEqualTo(1);

        int connected = (int) dark.stream().filter(h -> !h.disconnected()).count();
        Awaitility.await().untilAsserted(() -> assertThat(told("S1-F1-%")).isEqualTo(connected));
        assertThat(count("SELECT coalesce(max(n), 0) FROM (SELECT count(*) AS n FROM notification WHERE kind = 'POWER_CUT' AND home_id LIKE 'S1-%' GROUP BY home_id) x"))
                .as("messages per home").isEqualTo(1);

        assertThat(b.get("/api/homes/S1-F1-T1-H01/status").get("answer").asString()).startsWith("It is not only your house. Feeder S1-F1 is down");
        assertThat(b.get("/api/homes/S1-F2-T1-H01/status").get("answer").asString()).isEqualTo("No known power cut in your area.");
    }

    static int told(String homes) {
        return count("SELECT count(*) FROM notification WHERE kind = 'POWER_CUT' AND home_id LIKE ?", homes);
    }

    @Test
    @Order(2)
    void homesThatStayDarkAfterTheRepairGetTheirOwnOutage() throws Exception {
        a.signals(POWER_LOST, homes("S2-F1"), Instant.now());
        awaitOpen("S2", "S2-F1 CREW_ASSIGNED");
        long feederOutage = db.queryForObject("SELECT id FROM outage WHERE node_id = 'S2-F1'", Long.class);

        List<Home> back = homes("S2-F1").stream().filter(h -> !h.transformerId().equals("S2-F1-T4")).toList();
        a.signals(POWER_RESTORED, back, Instant.now());
        awaitOpen("S2");
        assertThat(count("SELECT count(*) FROM crew WHERE zone_id = 'S2' AND status = 'AVAILABLE'")).as("crew is free again").isEqualTo(2);

        awaitOpen("S2", "S2-F1-T4 CREW_ASSIGNED");
        assertThat(db.queryForObject("SELECT id FROM outage WHERE node_id = 'S2-F1-T4' AND status = 'CREW_ASSIGNED'", Long.class))
                .isGreaterThan(feederOutage);
    }

    @Test
    @Order(3)
    void threeDarkFeedersMeanTheSubstationFailed() throws Exception {
        for (String feeder : List.of("S3-F1", "S3-F2", "S3-F3")) {
            a.signals(POWER_LOST, homes(feeder), Instant.now());
        }
        awaitOpen("S3", "S3 CREW_ASSIGNED");
        assertThat(count("SELECT count(*) FROM outage WHERE substation_id = 'S3' AND level = 'FEEDER' AND status <> 'MERGED'")).isZero();
        a.signals(POWER_RESTORED, homes("S3"), Instant.now());
        awaitOpen("S3");
    }

    @Test
    @Order(4)
    void peopleAloneAreEnoughAndEveryoneSeesTheirOwnReportAtOnce() throws Exception {
        assertThat(a.report("S4-F1-T1-H01", "NO_POWER")).isEqualTo("ACCEPTED");
        var mine = b.get("/api/homes/S4-F1-T1-H01/status"); // the other server
        assertThat(mine.get("yourReportAt").isNull()).isFalse();
        assertThat(mine.get("answer").asString()).isEqualTo("It looks like only your house. Check your main switch first.");
        assertThat(b.report("S4-F1-T1-H01", "NO_POWER")).isEqualTo("DUPLICATE");
        assertThat(a.report("S4-F1-T1-H20", "NO_POWER")).isEqualTo("DISCONNECTED");

        for (int h = 2; h <= 5; h++) {
            a.report("S4-F1-T1-H0" + h, "NO_POWER");
        }
        Awaitility.await().untilAsserted(() -> assertThat(open("S4")).singleElement().asString().startsWith("S4-F1-T1 "));
        assertThat(a.get("/api/homes/S4-F1-T1-H01/status").get("neighboursReporting").asInt()).isEqualTo(4);

        Awaitility.await().untilAsserted(() -> assertThat(open("S4")).containsExactly("S4-F1-T1 CREW_ASSIGNED"));
        String crew = db.queryForObject("SELECT id FROM crew WHERE outage_id IS NOT NULL AND zone_id = 'S4'", String.class);
        assertThat(a.post("/api/crews/" + crew + "/complete", Map.of(), "crew").statusCode()).isEqualTo(200);
        awaitOpen("S4");
        Thread.sleep(8000); // longer than the settle time: old complaints must not open it again
        assertThat(open("S4")).isEmpty();
    }

    @Test
    @Order(5)
    void anUnreadableMessageIsSetAsideAndDoesNotBlockTheOthers() throws Exception {
        int partition = partitionOf("S5-F1");
        try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers", infra.kafka.bootstrap()), new StringSerializer(), new ByteArraySerializer())) {
            producer.send(new ProducerRecord<>(Topics.SIGNALS, partition, "S5-F1", new byte[]{9, 9, 9, 9})).get();
        }
        a.signals(POWER_LOST, homes("S5-F1-T1"), Instant.now());
        awaitOpen("S5", "S5-F1-T1 CREW_ASSIGNED");
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", infra.kafka.bootstrap()), new StringDeserializer(), new ByteArrayDeserializer())) {
            TopicPartition dead = new TopicPartition(Topics.DEAD_SIGNALS, 0);
            consumer.assign(List.of(dead));
            assertThat(consumer.endOffsets(List.of(dead)).get(dead)).isPositive();
        }
    }

    static int partitionOf(String feeder) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(feeder.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 12);
    }

    @Test
    @Order(6)
    void nothingIsLostWhenRedisDies() throws Exception {
        assertThat(a.report("S6-F1-T1-H01", "NO_POWER")).isEqualTo("ACCEPTED");
        infra.redis.crash();

        assertThat(a.report("S6-F1-T1-H01", "NO_POWER")).as("PostgreSQL remembers").isEqualTo("DUPLICATE");
        assertThat(b.report("S6-F1-T1-H02", "NO_POWER")).isEqualTo("ACCEPTED");
        var status = b.get("/api/homes/S6-F1-T1-H01/status");
        assertThat(status.get("yourReportAt").isNull()).isFalse();
        assertThat(status.get("neighboursReporting").asInt()).isEqualTo(1);

        a.signals(POWER_LOST, homes("S6-F2"), Instant.now());
        awaitOpen("S6-F2", "S6-F2 CREW_ASSIGNED"); // detection, messages and crew dispatch all work without Redis
        assertThat(b.get("/api/homes/S6-F2-T1-H01/status").get("answer").asString()).startsWith("It is not only your house.");

        infra.redis.startAgain();
        Awaitility.await().untilAsserted(() -> {
            b.get("/api/homes/S6-F2-T1-H01/status");
            assertThat(redisHas("status:S6-F2-T1")).as("cache fills again").isTrue();
        });
    }

    static boolean redisHas(String key) throws Exception {
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", infra.redis.port())) {
            s.getOutputStream().write(("EXISTS " + key + "\r\n").getBytes());
            byte[] answer = new byte[16];
            int n = s.getInputStream().read(answer);
            return new String(answer, 0, n).startsWith(":1");
        }
    }

    @Test
    @Order(7)
    void killingAServerInTheMiddleOfACutLosesNothing() throws Exception {
        List<String> feeders = CITY.requireNode("S7").nodes().stream().limit(2).map(n -> n.id()).toList();
        for (String feeder : feeders) { // 40% of each feeder's meters: not yet enough to judge it dark
            a.signals(POWER_LOST, everyFifth(homes(feeder), 0, 1), Instant.now());
        }
        a.kill();
        for (String feeder : feeders) { // only together with the first part is this enough
            b.signals(POWER_LOST, everyFifth(homes(feeder), 2, 3), Instant.now());
        }
        awaitOpen("S7", "S7-F1 CREW_ASSIGNED", "S7-F2 CREW_ASSIGNED");
        assertThat(count("SELECT count(*) FROM outage WHERE node_id IN ('S7-F1', 'S7-F2')")).isEqualTo(2);
        a = server("a", 28081);
    }

    static List<Home> everyFifth(List<Home> homes, int... wanted) {
        List<Home> result = new ArrayList<>();
        List<Home> metered = homes.stream().filter(Home::metered).toList();
        for (int i = 0; i < metered.size(); i++) {
            for (int w : wanted) {
                if (i % 5 == w) {
                    result.add(metered.get(i));
                }
            }
        }
        return result;
    }

    @Test
    @Order(8)
    void theWholeDetectorStateCanBeRebuiltFromTheLog() throws Exception {
        a.signals(POWER_LOST, homes("S8-F1"), Instant.now());
        awaitOpen("S8", "S8-F1 CREW_ASSIGNED");
        List<Map<String, Object>> before = db.queryForList("SELECT id, node_id, status FROM outage WHERE status IN ('CONFIRMED', 'CREW_ASSIGNED') ORDER BY id");
        Thread.sleep(2500); // the last signals are in a checkpoint too
        Map<String, String> stateBefore = detectorState();
        assertThat(stateBefore).containsKey("S8-F1");

        a.kill();
        b.kill();
        db.update("DELETE FROM feeder_checkpoint");
        db.update("DELETE FROM partition_checkpoint");
        a = server("a", 28081);
        b = server("b", 28082);

        Awaitility.await().untilAsserted(() -> assertThat(detectorState()).isEqualTo(stateBefore));
        Thread.sleep(3000); // several rounds of judging
        assertThat(db.queryForList("SELECT id, node_id, status FROM outage WHERE status IN ('CONFIRMED', 'CREW_ASSIGNED') ORDER BY id")).isEqualTo(before);

        a.signals(POWER_RESTORED, homes("S8-F1"), Instant.now());
        awaitOpen("S8");
    }

    /** What the detectors believe about every home, per feeder, in a fixed order so two snapshots can be compared. */
    static Map<String, String> detectorState() {
        Map<String, String> state = new java.util.TreeMap<>();
        db.query("""
                SELECT feeder_id, (SELECT string_agg(h::text, ',' ORDER BY h::text) FROM jsonb_array_elements(homes) h) AS homes
                FROM feeder_checkpoint""", rs -> {
            state.put(rs.getString("feeder_id"), String.valueOf(rs.getString("homes")));
        });
        return state;
    }
}
