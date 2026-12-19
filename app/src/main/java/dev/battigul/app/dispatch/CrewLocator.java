package dev.battigul.app.dispatch;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.RedisSafely;
import dev.battigul.core.crew.Crew;
import dev.battigul.core.crew.Job;
import dev.battigul.core.grid.Geo;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.data.redis.domain.geo.Metrics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds free crews near an outage. Redis GEO answers "who is near" and PostgreSQL has the last word on "who is free",
 * so an outdated Redis can only make the search worse, never the result wrong.
 */
@Component
public class CrewLocator {

    private static final String FREE = "crews:free";
    private static final int CANDIDATES = 10;
    private static final String SELECT = """
            SELECT c.id, c.zone_id, c.lat, c.lon,
                   (SELECT count(*) FROM outage_event e
                    WHERE e.crew_id = c.id AND e.type = 'CREW_ASSIGNED' AND e.at >= date_trunc('day', now())) AS jobs
            FROM crew c WHERE c.status = 'AVAILABLE'""";
    private static final RowMapper<Crew> ROW = (rs, i) -> new Crew(rs.getString("id"), rs.getString("zone_id"),
            rs.getDouble("lat"), rs.getDouble("lon"), rs.getInt("jobs"));

    private final RedisSafely redis;
    private final JdbcTemplate db;
    private final double radiusKm;

    CrewLocator(RedisSafely redis, JdbcTemplate db, BattiGulProperties props) {
        this.redis = redis;
        this.db = db;
        this.radiusKm = props.dispatch().radiusKm();
    }

    public List<Crew> freeCrewsNear(Job job) {
        List<String> near = redis.call(r -> r.opsForGeo().search(FREE,
                        GeoReference.fromCoordinate(new Point(job.lon(), job.lat())),
                        new Distance(radiusKm, Metrics.KILOMETERS),
                        RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(CANDIDATES))
                .getContent().stream().map(hit -> hit.getContent().getName()).toList(), List::of);
        if (!near.isEmpty()) {
            List<Crew> free = db.query(SELECT + " AND c.id = ANY (?)", ROW, (Object) near.toArray(String[]::new));
            if (!free.isEmpty()) {
                return free;
            }
        }
        // Redis is down, empty or outdated: ask the source of truth.
        return db.query(SELECT, ROW).stream()
                .filter(c -> Geo.km(job.lat(), job.lon(), c.lat(), c.lon()) <= radiusKm).toList();
    }

    /** Copies all free crews to Redis. Run now and then, it repairs whatever single updates missed. */
    public void refresh() {
        Map<String, Point> free = new HashMap<>();
        db.query("SELECT id, lat, lon FROM crew WHERE status = 'AVAILABLE'", rs -> {
            free.put(rs.getString("id"), new Point(rs.getDouble("lon"), rs.getDouble("lat")));
        });
        redis.tell(r -> {
            List<String> inRedis = List.copyOf(r.opsForZSet().range(FREE, 0, -1)); // a GEO set is a sorted set inside
            Object[] gone = inRedis.stream().filter(id -> !free.containsKey(id)).toArray();
            if (gone.length > 0) {
                r.opsForZSet().remove(FREE, gone);
            }
            if (!free.isEmpty()) {
                r.opsForGeo().add(FREE, free);
            }
        });
    }

    public void add(String crewId) {
        db.query("SELECT lat, lon FROM crew WHERE id = ?", rs -> {
            Point at = new Point(rs.getDouble("lon"), rs.getDouble("lat"));
            redis.tell(r -> r.opsForGeo().add(FREE, at, crewId));
        }, crewId);
    }

    public void remove(String crewId) {
        redis.tell(r -> r.opsForZSet().remove(FREE, crewId));
    }
}
