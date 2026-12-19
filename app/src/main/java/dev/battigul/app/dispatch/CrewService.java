package dev.battigul.app.dispatch;

import dev.battigul.app.outage.OutageService;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Service
public class CrewService {

    public record CrewView(String id, String zoneId, double lat, double lon, String status, Long outageId) {
    }

    public enum OffDuty { OK, LAST_IN_ZONE, BUSY, UNKNOWN_CREW }

    private static final RowMapper<CrewView> ROW = (rs, i) -> new CrewView(rs.getString("id"), rs.getString("zone_id"),
            rs.getDouble("lat"), rs.getDouble("lon"), rs.getString("status"), rs.getObject("outage_id", Long.class));
    private static final int ATTEMPTS = 5;

    private final JdbcTemplate db;
    private final TransactionTemplate serializable;
    private final CrewLocator locator;
    private final OutageService outages;

    CrewService(JdbcTemplate db, PlatformTransactionManager txManager, CrewLocator locator, OutageService outages) {
        this.db = db;
        this.serializable = new TransactionTemplate(txManager);
        this.serializable.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        this.locator = locator;
        this.outages = outages;
    }

    public List<CrewView> all() {
        return db.query("SELECT * FROM crew ORDER BY id", ROW);
    }

    /**
     * Goes off duty unless this is the last crew of its zone. Two crews doing this together is the write-skew problem:
     * each sees the other still on duty, each changes only its own row, and the zone ends up empty. No row lock
     * notices, because they touch different rows. SERIALIZABLE does, and cancels one of them; that one tries again
     * and now sees the truth.
     */
    public OffDuty goOffDuty(String crewId) {
        for (int attempt = 1; ; attempt++) {
            try {
                OffDuty result = serializable.execute(s -> tryGoOffDuty(crewId));
                if (result == OffDuty.OK) {
                    locator.remove(crewId);
                }
                return result;
            } catch (ConcurrencyFailureException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
            }
        }
    }

    private OffDuty tryGoOffDuty(String crewId) {
        List<CrewView> found = db.query("SELECT * FROM crew WHERE id = ?", ROW, crewId);
        if (found.isEmpty()) {
            return OffDuty.UNKNOWN_CREW;
        }
        CrewView crew = found.getFirst();
        switch (crew.status()) {
            case "BUSY" -> {
                return OffDuty.BUSY;
            }
            case "OFF_DUTY" -> {
                return OffDuty.OK;
            }
            default -> {
                long others = db.queryForObject("SELECT count(*) FROM crew WHERE zone_id = ? AND id <> ? AND status <> 'OFF_DUTY'",
                        Long.class, crew.zoneId(), crewId);
                if (others == 0) {
                    return OffDuty.LAST_IN_ZONE;
                }
                db.update("UPDATE crew SET status = 'OFF_DUTY' WHERE id = ?", crewId);
                return OffDuty.OK;
            }
        }
    }

    public void goOnDuty(String crewId) {
        if (db.update("UPDATE crew SET status = 'AVAILABLE' WHERE id = ? AND status = 'OFF_DUTY'", crewId) == 1) {
            locator.add(crewId);
        }
    }

    /** The crew reports its repair as done. */
    public long completeJob(String crewId) {
        List<Long> job = db.queryForList("SELECT outage_id FROM crew WHERE id = ? AND status = 'BUSY'", Long.class, crewId);
        if (job.isEmpty()) {
            throw new IllegalArgumentException("crew " + crewId + " has no job");
        }
        outages.completeJob(job.getFirst());
        return job.getFirst();
    }
}
