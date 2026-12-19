package dev.battigul.app.detect;

import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.OutageService.Ownership;
import dev.battigul.core.detect.FeederState;
import dev.battigul.core.detect.FeederState.SavedHome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Saves what a detector believes together with the log position it belongs to. Both are written in one transaction,
 * so after a crash the next owner loads a state and an offset that fit together, and replays only what came after.
 */
@Repository
public class CheckpointStore {

    public record Checkpoint(long nextOffset, Map<String, List<SavedHome>> feeders) {
    }

    private static final TypeReference<List<SavedHome>> HOMES = new TypeReference<>() {
    };

    private final JdbcTemplate db;
    private final FenceService fence;
    private final JsonMapper json;

    CheckpointStore(JdbcTemplate db, FenceService fence, JsonMapper json) {
        this.db = db;
        this.fence = fence;
        this.json = json;
    }

    /** With no checkpoint the answer is offset 0: the whole state is rebuilt from the log. */
    @Transactional(readOnly = true)
    public Checkpoint load(int partition) {
        Map<String, List<SavedHome>> feeders = new HashMap<>();
        db.query("SELECT feeder_id, homes FROM feeder_checkpoint WHERE partition_no = ?", rs -> {
            feeders.put(rs.getString("feeder_id"), json.readValue(rs.getString("homes"), HOMES));
        }, partition);
        List<Long> offset = db.queryForList("SELECT next_offset FROM partition_checkpoint WHERE partition_no = ?", Long.class, partition);
        return new Checkpoint(offset.isEmpty() ? 0 : offset.getFirst(), feeders);
    }

    @Transactional
    public void save(Ownership owner, int partition, long nextOffset, Collection<FeederState> changed) {
        fence.check(owner.resource(), owner.token());
        db.batchUpdate("""
                INSERT INTO feeder_checkpoint (feeder_id, partition_no, homes) VALUES (?, ?, ?::jsonb)
                ON CONFLICT (feeder_id) DO UPDATE SET homes = excluded.homes""", changed, 100, (ps, s) -> {
            ps.setString(1, s.feeder().id());
            ps.setInt(2, partition);
            ps.setString(3, json.writeValueAsString(s.save()));
        });
        db.update("""
                INSERT INTO partition_checkpoint (partition_no, next_offset) VALUES (?, ?)
                ON CONFLICT (partition_no) DO UPDATE SET next_offset = excluded.next_offset""", partition, nextOffset);
    }
}
