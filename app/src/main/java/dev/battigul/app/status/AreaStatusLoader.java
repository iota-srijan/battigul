package dev.battigul.app.status;

import dev.battigul.app.status.AreaStatus.State;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.NodeKind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** Works out the status of an area from PostgreSQL. Correct, but too slow to run for every visitor. */
@Component
public class AreaStatusLoader {

    private static final int ENOUGH_HISTORY = 5;

    private final Grid grid;
    private final JdbcTemplate db;
    private final Counter loads;

    AreaStatusLoader(Grid grid, JdbcTemplate db, MeterRegistry metrics) {
        this.grid = grid;
        this.db = db;
        this.loads = metrics.counter("battigul.status.loads");
    }

    private record OpenOutage(long id, String nodeId, String level, String status, int homes, Instant since, String crewId) {
    }

    /**
     * Three queries, one after the other. Never start one inside the row mapper of another: each request would then
     * hold one connection while waiting for a second, and a busy pool locks up for good.
     */
    public AreaStatus load(String transformerId) {
        loads.increment();
        String[] path = grid.requireNode(transformerId).pathToRoot().stream().map(GridNode::id).toArray(String[]::new);
        Timestamp at = db.queryForObject(
                "SELECT max(restored_at) FROM outage WHERE node_id = ANY (?) AND restored_at > now() - interval '1 hour'",
                Timestamp.class, (Object) path);
        Instant restored = at == null ? null : at.toInstant();
        List<OpenOutage> open = db.query("""
                SELECT id, node_id, level, status, homes_affected, opened_at, crew_id FROM outage
                WHERE node_id = ANY (?) AND status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED')
                ORDER BY homes_affected DESC LIMIT 1""", (rs, i) -> new OpenOutage(rs.getLong("id"), rs.getString("node_id"),
                rs.getString("level"), rs.getString("status"), rs.getInt("homes_affected"),
                rs.getTimestamp("opened_at").toInstant(), rs.getString("crew_id")), (Object) path);
        if (open.isEmpty()) {
            return new AreaStatus(transformerId, State.OK, null, null, null, null, null, null, null, null, null, restored);
        }
        OpenOutage o = open.getFirst();
        Integer[] eta = usualDuration(o.level());
        return new AreaStatus(transformerId, o.status().equals("SUSPECTED") ? State.CHECKING : State.OUTAGE, o.id(), o.nodeId(),
                NodeKind.valueOf(o.level()), o.status(), o.homes(), o.since(), o.crewId(), eta[0], eta[1], restored);
    }

    /** Percentiles of the last 50 outages of this size. An average would be ruined by one outage that took two days. */
    private Integer[] usualDuration(String level) {
        return db.queryForObject("""
                SELECT count(*) AS n, percentile_cont(0.5) WITHIN GROUP (ORDER BY minutes) AS p50,
                       percentile_cont(0.9) WITHIN GROUP (ORDER BY minutes) AS p90
                FROM (SELECT extract(epoch FROM restored_at - opened_at) / 60 AS minutes FROM outage
                      WHERE level = ? AND restored_at IS NOT NULL ORDER BY restored_at DESC LIMIT 50) recent""",
                (rs, i) -> rs.getInt("n") < ENOUGH_HISTORY ? new Integer[]{null, null}
                        : new Integer[]{(int) Math.ceil(rs.getDouble("p50")), (int) Math.ceil(rs.getDouble("p90"))}, level);
    }
}
