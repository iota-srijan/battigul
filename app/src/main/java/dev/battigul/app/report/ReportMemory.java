package dev.battigul.app.report;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.RedisSafely;
import dev.battigul.core.report.Checks;
import dev.battigul.core.report.ReportRequest.Kind;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Short-term memory for reports, in Redis. Everything here can also be answered from PostgreSQL, only slower. */
@Component
public class ReportMemory implements Checks.RateLimiter, Checks.FirstTime {

    /** Count and expiry must happen together. A crash between INCR and PEXPIRE would lock the client out for ever. */
    private static final RedisScript<Long> COUNT = RedisScript.of("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return n""", Long.class);

    private final RedisSafely redis;
    private final JdbcTemplate db;
    private final Duration window;
    private final int perMinute;

    ReportMemory(RedisSafely redis, JdbcTemplate db, BattiGulProperties props) {
        this.redis = redis;
        this.db = db;
        this.window = props.reports().window();
        this.perMinute = props.reports().perMinute();
    }

    /** Without Redis there is no limit: losing some protection is better than refusing real reports in a storm. */
    @Override
    public boolean allow(String clientKey) {
        return redis.call(r -> r.execute(COUNT, List.of("limit:" + clientKey), "60000") <= perMinute, () -> true);
    }

    /** SET NX EX: remember the report unless it is already there. Without Redis, {@link ReportService} still checks. */
    @Override
    public boolean isFirst(String homeId, Kind kind, Instant at) {
        return redis.call(r -> Boolean.TRUE.equals(
                r.opsForValue().setIfAbsent(key(homeId, kind), "" + at.toEpochMilli(), window)), () -> true);
    }

    /** The report was not saved after all, so the next try must not be called a duplicate. */
    void forget(String homeId, Kind kind) {
        redis.tell(r -> r.delete(key(homeId, kind)));
    }

    void saved(String homeId, String transformerId, Kind kind, Instant at) {
        redis.tell(r -> {
            String neighbours = "reports:" + transformerId;
            if (kind == Kind.NO_POWER) {
                r.opsForZSet().add(neighbours, homeId, at.toEpochMilli()); // same home again: only the time changes
                r.expire(neighbours, window);
                r.delete(key(homeId, Kind.POWER_BACK));
            } else {
                r.opsForZSet().remove(neighbours, homeId);
                r.delete(key(homeId, Kind.NO_POWER));
            }
            r.opsForZSet().removeRangeByScore(neighbours, 0, at.minus(window).toEpochMilli());
        });
    }

    /** How many homes on this transformer said "no power" within the window. */
    public int neighboursDark(String transformerId, Instant now) {
        Instant since = now.minus(window);
        return redis.call(r -> r.opsForZSet().count("reports:" + transformerId, since.toEpochMilli(), Double.MAX_VALUE).intValue(),
                () -> db.queryForObject("""
                        SELECT count(*) FROM (SELECT DISTINCT ON (home_id) kind FROM citizen_report
                                              WHERE transformer_id = ? AND at > ? ORDER BY home_id, at DESC) latest
                        WHERE kind = 'NO_POWER'""", Integer.class, transformerId, Timestamp.from(since)));
    }

    /**
     * When this home last said "no power". People must see their own report at once (read-your-own-writes), and the
     * shared status cache may be a few seconds old, so this is looked up separately.
     */
    public Optional<Instant> ownReport(String homeId, Instant now) {
        return redis.call(r -> Optional.ofNullable(r.opsForValue().get(key(homeId, Kind.NO_POWER)))
                        .map(ms -> Instant.ofEpochMilli(Long.parseLong(ms))),
                () -> db.query("SELECT kind, at FROM citizen_report WHERE home_id = ? AND at > ? ORDER BY at DESC LIMIT 1",
                        (rs, i) -> rs.getString("kind").equals("NO_POWER") ? Optional.of(rs.getTimestamp("at").toInstant()) : Optional.<Instant>empty(),
                        homeId, Timestamp.from(now.minus(window))).stream().findFirst().flatMap(o -> o));
    }

    private static String key(String homeId, Kind kind) {
        return "report:" + homeId + ":" + kind;
    }
}
