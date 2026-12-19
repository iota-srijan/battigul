package dev.battigul.app;

import dev.battigul.app.config.RedisSafely;
import dev.battigul.app.dispatch.CrewService;
import dev.battigul.app.dispatch.CrewService.OffDuty;
import dev.battigul.app.dispatch.Leadership;
import dev.battigul.app.kafka.EventPublisher.Message;
import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.FenceService.StaleOwnerException;
import dev.battigul.app.outage.Outbox;
import dev.battigul.app.outage.OutageService;
import dev.battigul.app.outage.OutageService.Ownership;
import dev.battigul.app.reliability.ReliabilityService;
import dev.battigul.app.report.ReportMemory;
import dev.battigul.app.report.ReportService;
import dev.battigul.app.status.AreaStatus;
import dev.battigul.app.status.AreaStatusLoader;
import dev.battigul.core.detect.Verdict;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.report.ReportDecision.Outcome;
import dev.battigul.core.report.ReportRequest.Kind;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The races. Each test first says what goes wrong without protection, then shows that it cannot happen here. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "battigul.detector.enabled=false", "battigul.dispatch.enabled=false", "battigul.city.substations=3"})
class ConcurrencyTest {

    static final TestInfra INFRA = TestInfra.start(29192);

    @DynamicPropertySource
    static void connect(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", INFRA.postgres::jdbcUrl);
        registry.add("battigul.kafka", INFRA.kafka::bootstrap);
        registry.add("battigul.redis.port", INFRA.redis::port);
    }

    @AfterAll
    static void stop() {
        // the JVM is about to end; closing here would pull the database away from the Spring context first
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                INFRA.close();
            } catch (Exception ignored) {
                // best effort
            }
        }));
    }

    @Autowired JdbcTemplate db;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager txManager;
    @Autowired CrewService crews;
    @Autowired OutageService outages;
    @Autowired FenceService fence;
    @Autowired RedisSafely redis;
    @Autowired Outbox outbox;
    @Autowired ReportService reports;
    @Autowired ReportMemory memory;
    @Autowired ReliabilityService reliability;
    @Autowired AreaStatusLoader loader;
    @Autowired Grid grid;

    @BeforeEach
    void clean() {
        db.update("UPDATE crew SET status = 'AVAILABLE', outage_id = NULL");
        db.execute("TRUNCATE outage, outage_event, notification, citizen_report, feeder_verdict, fence, reliability_report CASCADE");
        db.execute("TRUNCATE outbox");
        // TRUNCATE ... CASCADE also empties crew, because crew points at outage
        for (String zone : List.of("S1", "S2", "S3")) {
            for (int i = 1; i <= 2; i++) {
                db.update("INSERT INTO crew (id, zone_id, lat, lon, status) VALUES (?, ?, 21.2, 81.6, 'AVAILABLE') ON CONFLICT DO NOTHING", zone + "-C" + i, zone);
            }
        }
    }

    static <T> List<T> together(List<Callable<T>> tasks) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return task.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }

    long confirmedOutage(String transformerId) {
        GridNode t = grid.requireNode(transformerId);
        Map<String, Verdict> verdicts = new HashMap<>();
        t.parent().nodes().forEach(n -> verdicts.put(n.id(), n == t ? Verdict.DARK : Verdict.POWERED));
        verdicts.put(t.parent().id(), Verdict.POWERED);
        outages.applyVerdicts(new Ownership("setup", fence.take("setup", "test")), t.parent(), verdicts);
        return db.queryForObject("SELECT max(id) FROM outage WHERE node_id = ?", Long.class, transformerId);
    }

    // ---- write skew ------------------------------------------------------------------------------------------

    /** The bug, shown on purpose: both transactions read "2 on duty", both leave, nobody is left. */
    @Test
    void snapshotIsolationLetsBothCrewsLeave() throws Exception {
        try (Connection one = dataSource.getConnection(); Connection two = dataSource.getConnection()) {
            for (Connection c : List.of(one, two)) {
                c.setAutoCommit(false);
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            }
            assertThat(onDuty(one)).isEqualTo(2);
            assertThat(onDuty(two)).isEqualTo(2);
            leave(one, "S1-C1");
            leave(two, "S1-C2");
            one.commit();
            two.commit(); // no conflict: they changed different rows
            assertThat(onDuty(one)).isZero();
            one.rollback();
            for (Connection c : List.of(one, two)) {
                c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                c.setAutoCommit(true);
            }
        }
    }

    private static int onDuty(Connection c) throws Exception {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT count(*) FROM crew WHERE zone_id = 'S1' AND status <> 'OFF_DUTY'")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void leave(Connection c, String crew) throws Exception {
        try (Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE crew SET status = 'OFF_DUTY' WHERE id = '" + crew + "'");
        }
    }

    @Test
    void theServiceAlwaysKeepsOneCrewOnDuty() throws Exception {
        for (int round = 0; round < 30; round++) {
            db.update("UPDATE crew SET status = 'AVAILABLE'");
            List<OffDuty> results = together(List.of(() -> crews.goOffDuty("S1-C1"), () -> crews.goOffDuty("S1-C2")));
            assertThat(results).containsExactlyInAnyOrder(OffDuty.OK, OffDuty.LAST_IN_ZONE);
        }
    }

    // ---- ownership -------------------------------------------------------------------------------------------

    @Test
    void aServerThatFrozeCannotWriteAfterItWasReplaced() {
        long outage = confirmedOutage("S1-F1-T1");
        Leadership frozen = new Leadership("dispatcher", "server-1", Duration.ofMillis(200), redis, fence);
        Leadership next = new Leadership("dispatcher", "server-2", Duration.ofSeconds(5), redis, fence);
        Ownership old = frozen.tryLead().orElseThrow();
        assertThat(next.tryLead()).as("the lock is taken").isEmpty();

        pause(300); // server-1 is frozen and its lock expires
        Ownership current = next.tryLead().orElseThrow();
        assertThat(current.token()).isGreaterThan(old.token());

        assertThatThrownBy(() -> outages.assignCrew(old, outage, "S1", "S1-C1")).isInstanceOf(StaleOwnerException.class);
        assertThat(outages.assignCrew(current, outage, "S1", "S1-C2")).isTrue();
        assertThat(frozen.tryLead()).isEmpty();
        next.release();
        assertThat(frozen.tryLead()).as("free again without waiting for the expiry").isPresent();
        frozen.release();
    }

    @Test
    void oneCrewIsNeverSentToTwoOutages() throws Exception {
        long first = confirmedOutage("S1-F1-T1");
        long second = confirmedOutage("S2-F1-T1");
        Ownership owner = new Ownership("dispatcher", fence.take("dispatcher", "test"));
        for (int round = 0; round < 10; round++) {
            List<Boolean> results = together(List.of(
                    () -> outages.assignCrew(owner, first, "S1", "S3-C1"),
                    () -> outages.assignCrew(owner, second, "S2", "S3-C1")));
            assertThat(results).containsExactlyInAnyOrder(true, false);
            db.update("UPDATE crew SET status = 'AVAILABLE', outage_id = NULL");
            db.update("UPDATE outage SET status = 'CONFIRMED', crew_id = NULL");
        }
    }

    @Test
    void twoDetectorsCannotOpenTheSameOutageTwice() throws Exception {
        GridNode feeder = grid.requireNode("S1-F1");
        Map<String, Verdict> dark = new HashMap<>(Map.of("S1-F1", Verdict.DARK));
        feeder.nodes().forEach(t -> dark.put(t.id(), Verdict.DARK));
        Ownership owner = new Ownership("signals-0", fence.take("signals-0", "test"));
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> outages.applyVerdicts(owner, feeder, dark));
        }
        assertThat(together(tasks)).containsOnly(true);
        assertThat(db.queryForObject("SELECT count(*) FROM outage", Integer.class)).isEqualTo(1);
        // and if the code had a bug, the database would still refuse
        assertThatThrownBy(() -> db.update("""
                INSERT INTO outage (id, node_id, substation_id, level, status, homes_affected, opened_at, version)
                VALUES (999999, 'S1-F1', 'S1', 'FEEDER', 'SUSPECTED', 1, now(), 0)""")).isInstanceOf(DuplicateKeyException.class);
    }

    /** A query inside the row mapper of another query needs two connections at once, and a busy pool then locks up. */
    @Test
    void manyVisitorsDoNotLockUpTheConnectionPool() throws Exception {
        confirmedOutage("S1-F1-T1");
        List<Callable<AreaStatus.State>> visits = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            visits.add(() -> loader.load("S1-F1-T1").state());
        }
        assertThat(together(visits)).hasSize(200).containsOnly(AreaStatus.State.OUTAGE);
    }

    // ---- messages --------------------------------------------------------------------------------------------

    @Test
    void aRolledBackChangeSendsNoMessage() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            outbox.add(List.of(new Message("outage-events", null, "S1", new byte[]{1})));
            throw new IllegalStateException("something failed later in the transaction");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(db.queryForObject("SELECT count(*) FROM outbox", Integer.class)).isZero();
        assertThatThrownBy(() -> outbox.add(List.of())).as("only allowed inside a transaction").isInstanceOf(RuntimeException.class);
    }

    @Test
    void tenImpatientTapsAreOneReport() throws Exception {
        List<Callable<Outcome>> taps = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            taps.add(() -> reports.submit("S1-F1-T2-H01", Kind.NO_POWER, "phone").outcome());
        }
        List<Outcome> outcomes = together(taps);
        assertThat(outcomes).filteredOn(o -> o == Outcome.ACCEPTED).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o == Outcome.DUPLICATE).hasSize(9);
        assertThat(db.queryForObject("SELECT count(*) FROM citizen_report", Integer.class)).isEqualTo(1);
        assertThat(reports.submit("S1-F1-T2-H01", Kind.POWER_BACK, "phone").outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(reports.submit("S1-F1-T2-H01", Kind.NO_POWER, "phone").outcome()).as("a new cut").isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    void theRateLimitHoldsForManyRequestsAtOnce() throws Exception {
        List<Callable<Boolean>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            calls.add(() -> memory.allow("one-noisy-client"));
        }
        assertThat(together(calls)).filteredOn(allowed -> allowed).hasSize(20);
        assertThat(memory.allow("someone-else")).isTrue();
    }

    // ---- batch -----------------------------------------------------------------------------------------------

    @Test
    void theReliabilityReportAddsUpAndCanBeBuiltAgain() {
        // feeder S1-F1 has 250 homes: one cut of 50 homes for 60 minutes, one cut of the whole feeder for 30
        insertFinished(1, "S1-F1-T1", "TRANSFORMER", 50, 60, "CLOSED");
        insertFinished(2, "S1-F1", "FEEDER", 250, 30, "RESTORED");
        insertFinished(3, "S1-F1-T2", "TRANSFORMER", 50, 500, "MERGED");
        insertFinished(4, "S2", "SUBSTATION", 1250, 10, "CLOSED");
        reliability.build(YearMonth.of(2026, 11));
        var report = reliability.build(YearMonth.of(2026, 11));
        assertThat(report).hasSize(15);
        var s1f1 = report.stream().filter(r -> r.feederId().equals("S1-F1")).findFirst().orElseThrow();
        assertThat(s1f1.outages()).isEqualTo(2);
        assertThat(s1f1.saifi()).isEqualByComparingTo("1.2");           // (50 + 250) / 250
        assertThat(s1f1.saidiMinutes()).isEqualByComparingTo("42");     // (50 x 60 + 250 x 30) / 250
        assertThat(report).filteredOn(r -> r.feederId().startsWith("S2-"))
                .hasSize(5).allSatisfy(r -> assertThat(r.saidiMinutes()).isEqualByComparingTo("10"));
    }

    void insertFinished(long id, String node, String level, int homes, int minutes, String status) {
        db.update("""
                INSERT INTO outage (id, node_id, substation_id, level, status, homes_affected, opened_at, restored_at, version)
                VALUES (?, ?, split_part(?, '-', 1), ?, ?, ?, '2026-11-10T10:00:00Z', timestamptz '2026-11-10T10:00:00Z' + make_interval(mins => ?), 0)""",
                id + 1_000_000, node, node, level, status, homes, minutes);
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
