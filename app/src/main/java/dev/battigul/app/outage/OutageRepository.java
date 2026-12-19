package dev.battigul.app.outage;

import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.outage.Outage;
import dev.battigul.core.outage.OutageStatus;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Plain SQL on purpose: the locks, partial indexes and version checks are the interesting part here. */
@Repository
public class OutageRepository {

    private static final String OPEN = "status IN ('SUSPECTED', 'CONFIRMED', 'CREW_ASSIGNED')";

    static final RowMapper<Outage> ROW = (rs, i) -> new Outage(
            rs.getLong("id"), rs.getString("node_id"), NodeKind.valueOf(rs.getString("level")),
            rs.getInt("homes_affected"), rs.getLong("version"), OutageStatus.valueOf(rs.getString("status")),
            instant(rs.getTimestamp("opened_at")), instant(rs.getTimestamp("confirmed_at")),
            instant(rs.getTimestamp("restored_at")), instant(rs.getTimestamp("closed_at")),
            rs.getString("crew_id"), rs.getObject("parent_outage_id", Long.class));

    private final JdbcTemplate db;

    OutageRepository(JdbcTemplate db) {
        this.db = db;
    }

    /**
     * One writer at a time per substation, until the transaction ends. Merging touches a whole subtree, so row locks
     * alone would leave gaps: a lock on existing rows cannot stop a new row (a phantom) from appearing.
     */
    public void lockSubstation(String substationId) {
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))::text", "substation:" + substationId);
    }

    public long nextId() {
        return db.queryForObject("SELECT nextval('outage_id_seq')", Long.class);
    }

    public Optional<Outage> find(long id) {
        return db.query("SELECT * FROM outage WHERE id = ?", ROW, id).stream().findFirst();
    }

    public List<Outage> openUnder(String substationId) {
        return db.query("SELECT * FROM outage WHERE substation_id = ? AND " + OPEN, ROW, substationId);
    }

    public Map<String, Instant> restoredSince(String substationId, Instant since) {
        Map<String, Instant> result = new HashMap<>();
        db.query("SELECT node_id, max(restored_at) AS at FROM outage WHERE restored_at > ? AND substation_id = ? GROUP BY node_id",
                rs -> {
                    result.put(rs.getString("node_id"), instant(rs.getTimestamp("at")));
                }, Timestamp.from(since), substationId);
        return result;
    }

    public List<Outage> waitingForCrew(Instant confirmedBefore) {
        return db.query("SELECT * FROM outage WHERE status = 'CONFIRMED' AND confirmed_at <= ?", ROW, Timestamp.from(confirmedBefore));
    }

    public List<Outage> restoredBefore(Instant time) {
        return db.query("SELECT * FROM outage WHERE status = 'RESTORED' AND restored_at <= ? LIMIT 200", ROW, Timestamp.from(time));
    }

    public void insert(Outage o, String substationId) {
        db.update("""
                INSERT INTO outage (id, node_id, substation_id, level, status, homes_affected, opened_at, confirmed_at,
                                    restored_at, closed_at, crew_id, parent_outage_id, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)""",
                o.id(), o.nodeId(), substationId, o.level().name(), o.status().name(), o.homesAffected(),
                time(o.openedAt()), time(o.confirmedAt()), time(o.restoredAt()), time(o.closedAt()), o.crewId(), o.parentOutageId());
    }

    /** Optimistic locking: the update only counts if nobody changed the row since we read it. */
    public void update(Outage o) {
        int rows = db.update("""
                UPDATE outage SET status = ?, opened_at = ?, confirmed_at = ?, restored_at = ?, closed_at = ?, crew_id = ?,
                                  parent_outage_id = ?, version = version + 1
                WHERE id = ? AND version = ?""",
                o.status().name(), time(o.openedAt()), time(o.confirmedAt()), time(o.restoredAt()), time(o.closedAt()),
                o.crewId(), o.parentOutageId(), o.id(), o.version());
        if (rows != 1) {
            throw new OptimisticLockingFailureException("outage " + o.id() + " was changed by someone else");
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Timestamp time(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
