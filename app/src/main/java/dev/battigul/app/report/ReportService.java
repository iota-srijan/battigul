package dev.battigul.app.report;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.outage.Outbox;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.report.Checks;
import dev.battigul.core.report.ReportChain;
import dev.battigul.core.report.ReportDecision;
import dev.battigul.core.report.ReportDecision.Outcome;
import dev.battigul.core.report.ReportRequest;
import dev.battigul.core.report.ReportRequest.Kind;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Takes reports from people. */
@Service
public class ReportService {

    private final Grid grid;
    private final ReportMemory memory;
    private final ReportChain chain;
    private final Outbox outbox;
    private final EventPublisher publisher;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Duration window;

    ReportService(Grid grid, ReportMemory memory, Outbox outbox, EventPublisher publisher, JdbcTemplate db,
                  PlatformTransactionManager txManager, Clock clock, BattiGulProperties props) {
        this.grid = grid;
        this.memory = memory;
        this.outbox = outbox;
        this.publisher = publisher;
        this.db = db;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
        this.window = props.reports().window();
        this.chain = new ReportChain(List.of(
                Checks.rateLimit(memory),
                Checks.knownHome(grid),
                Checks.connected(grid),
                Checks.plannedWork(this::plannedWorkUntil),
                Checks.notDuplicate(memory)));
    }

    public ReportDecision submit(String homeId, Kind kind, String clientKey) {
        Instant now = clock.instant();
        ReportDecision decision = chain.decide(new ReportRequest(homeId, kind, clientKey, now));
        if (!decision.accepted()) {
            return decision;
        }
        GridNode transformer = grid.transformerOf(grid.home(homeId).orElseThrow());
        boolean saved;
        try {
            saved = Boolean.TRUE.equals(tx.execute(s -> save(homeId, transformer, kind, now)));
        } catch (RuntimeException e) {
            memory.forget(homeId, kind);
            throw e;
        }
        if (!saved) {
            return new ReportDecision(Outcome.DUPLICATE, "We already have your report.");
        }
        memory.saved(homeId, transformer.id(), kind, now);
        return decision;
    }

    /**
     * Saves the report and the signal for the detector together. The duplicate check is repeated here, because Redis
     * may have been restarted and forgotten. The lock makes two taps at the same instant wait for each other.
     */
    private boolean save(String homeId, GridNode transformer, Kind kind, Instant now) {
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))::text", "home:" + homeId);
        List<String> latest = db.queryForList("SELECT kind FROM citizen_report WHERE home_id = ? AND at > ? ORDER BY at DESC, id DESC LIMIT 1",
                String.class, homeId, Timestamp.from(now.minus(window)));
        if (!latest.isEmpty() && latest.getFirst().equals(kind.name())) {
            return false;
        }
        db.update("INSERT INTO citizen_report (home_id, transformer_id, kind, at) VALUES (?, ?, ?, ?)",
                homeId, transformer.id(), kind.name(), Timestamp.from(now));
        SignalType type = kind == Kind.NO_POWER ? SignalType.CITIZEN_NO_POWER : SignalType.CITIZEN_POWER_BACK;
        outbox.add(List.of(publisher.signalMessage(transformer.ancestor(NodeKind.FEEDER).id(),
                new Signal(UUID.randomUUID().toString(), type, homeId, now, now, null))));
        return true;
    }

    private Optional<Instant> plannedWorkUntil(String homeId, Instant at) {
        GridNode transformer = grid.transformerOf(grid.home(homeId).orElseThrow());
        String[] path = transformer.pathToRoot().stream().map(GridNode::id).toArray(String[]::new);
        Timestamp end = db.queryForObject("SELECT max(ends_at) FROM planned_work WHERE node_id = ANY (?) AND starts_at <= ? AND ends_at > ?",
                Timestamp.class, path, Timestamp.from(at), Timestamp.from(at));
        return Optional.ofNullable(end).map(Timestamp::toInstant);
    }
}
