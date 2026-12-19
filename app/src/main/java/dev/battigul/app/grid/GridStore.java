package dev.battigul.app.grid;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.core.grid.Grid;
import dev.battigul.core.grid.GridNode;
import dev.battigul.core.grid.Home;
import dev.battigul.core.grid.NodeKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Loads the grid once at startup. It changes maybe once a month and is read on every request, so each server keeps a
 * full copy in memory. The price: after a change to the grid, servers must be restarted.
 */
@Component
public class GridStore {

    private static final Logger log = LoggerFactory.getLogger(GridStore.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final BattiGulProperties props;

    GridStore(JdbcTemplate db, PlatformTransactionManager txManager, BattiGulProperties props) {
        this.db = db;
        this.tx = new TransactionTemplate(txManager);
        this.props = props;
    }

    public Grid loadOrCreate() {
        tx.executeWithoutResult(s -> {
            // two servers may start at the same moment on an empty database
            db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended('create-city', 0))::text");
            if (db.queryForObject("SELECT count(*) FROM grid_node", Long.class) == 0) {
                create(props.city().build());
            }
        });
        Grid grid = load();
        log.info("grid loaded: {} nodes, {} homes", grid.nodes().size(), grid.homes().size());
        return grid;
    }

    private Grid load() {
        Grid.Builder builder = Grid.builder();
        RowCallbackHandler node = rs -> builder.node(rs.getString("id"), NodeKind.valueOf(rs.getString("kind")),
                rs.getString("parent_id"), rs.getDouble("lat"), rs.getDouble("lon"));
        RowCallbackHandler home = rs -> builder.home(new Home(rs.getString("id"), rs.getString("transformer_id"),
                rs.getBoolean("metered"), rs.getBoolean("disconnected")));
        db.query("SELECT id, kind, parent_id, lat, lon FROM grid_node ORDER BY position", node);
        db.query("SELECT id, transformer_id, metered, disconnected FROM home ORDER BY id", home);
        return builder.build();
    }

    private void create(Grid city) {
        db.batchUpdate("""
                INSERT INTO grid_node (id, kind, parent_id, feeder_id, substation_id, lat, lon, home_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", city.nodes(), 1000, (ps, n) -> {
            ps.setString(1, n.id());
            ps.setString(2, n.kind().name());
            ps.setString(3, n.parent() == null ? null : n.parent().id());
            ps.setString(4, n.kind() == NodeKind.SUBSTATION ? null : n.ancestor(NodeKind.FEEDER).id());
            ps.setString(5, n.ancestor(NodeKind.SUBSTATION).id());
            ps.setDouble(6, n.lat());
            ps.setDouble(7, n.lon());
            ps.setInt(8, n.homeCount());
        });
        db.batchUpdate("""
                INSERT INTO home (id, transformer_id, feeder_id, substation_id, metered, disconnected)
                VALUES (?, ?, ?, ?, ?, ?)""", city.homes(), 5000, (ps, h) -> {
            GridNode t = city.transformerOf(h);
            ps.setString(1, h.id());
            ps.setString(2, t.id());
            ps.setString(3, t.ancestor(NodeKind.FEEDER).id());
            ps.setString(4, t.ancestor(NodeKind.SUBSTATION).id());
            ps.setBoolean(5, h.metered());
            ps.setBoolean(6, h.disconnected());
        });
        for (GridNode zone : city.ofKind(NodeKind.SUBSTATION)) {
            List<GridNode> feeders = zone.nodes();
            for (int i = 1; i <= props.crewsPerZone(); i++) {
                GridNode base = feeders.get((i - 1) % feeders.size());
                db.update("INSERT INTO crew (id, zone_id, lat, lon, status) VALUES (?, ?, ?, ?, 'AVAILABLE')",
                        zone.id() + "-C" + i, zone.id(), base.lat(), base.lon());
            }
        }
    }
}
