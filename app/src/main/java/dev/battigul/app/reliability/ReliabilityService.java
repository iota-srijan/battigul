package dev.battigul.app.reliability;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Batch job: how reliable was each feeder this month? Uses the two numbers electricity companies use.
 * SAIFI: how many cuts an average home had. SAIDI: how many minutes an average home was without power.
 *
 * <p>The result is derived data: deleted and built again from the outages, in one transaction. Running it twice, or
 * again after a bug fix, gives the right answer, and readers never see a half-built report.
 */
@Service
public class ReliabilityService {

    public record FeederReport(String feederId, int outages, BigDecimal saifi, BigDecimal saidiMinutes) {
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;

    ReliabilityService(JdbcTemplate db, PlatformTransactionManager txManager, Clock clock) {
        this.db = db;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    @Scheduled(cron = "0 30 0 * * *", zone = "UTC")
    void nightly() {
        YearMonth yesterday = YearMonth.from(clock.instant().atZone(ZoneOffset.UTC).minusDays(1));
        build(yesterday);
    }

    /** Merged outages are left out: their time is already counted in the bigger outage. */
    public List<FeederReport> build(YearMonth month) {
        Timestamp from = Timestamp.from(month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        Timestamp to = Timestamp.from(month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        tx.executeWithoutResult(s -> {
            db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended('reliability', 0))::text");
            db.update("DELETE FROM reliability_report WHERE month = ?", month.toString());
            db.update("""
                    INSERT INTO reliability_report (month, feeder_id, outages, saifi, saidi_minutes, built_at)
                    SELECT ?, f.id, count(o.id),
                           coalesce(sum(hit.homes)::numeric / f.home_count, 0),
                           coalesce(sum(hit.homes * extract(epoch FROM o.restored_at - o.opened_at) / 60) / f.home_count, 0),
                           now()
                    FROM grid_node f
                    LEFT JOIN (outage o JOIN grid_node n ON n.id = o.node_id)
                           ON (n.feeder_id = f.id OR n.id = f.substation_id)
                          AND o.status IN ('RESTORED', 'CLOSED') AND o.opened_at >= ? AND o.opened_at < ?
                    LEFT JOIN LATERAL (SELECT least(o.homes_affected, f.home_count) AS homes) hit ON o.id IS NOT NULL
                    WHERE f.kind = 'FEEDER'
                    GROUP BY f.id, f.home_count""", month.toString(), from, to);
        });
        return read(month);
    }

    public List<FeederReport> read(YearMonth month) {
        return db.query("SELECT * FROM reliability_report WHERE month = ? ORDER BY saidi_minutes DESC, feeder_id",
                (rs, i) -> new FeederReport(rs.getString("feeder_id"), rs.getInt("outages"),
                        rs.getBigDecimal("saifi"), rs.getBigDecimal("saidi_minutes")), month.toString());
    }
}
