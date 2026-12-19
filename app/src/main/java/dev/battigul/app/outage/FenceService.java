package dev.battigul.app.outage;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Fencing tokens. Taking over a job gives you a number higher than everyone before you. Every write then proves it
 * still has the newest number, inside the same transaction. A server that froze, lost its job and woke up again
 * fails that check, even though it still believes it is in charge.
 *
 * <p>The counter lives in PostgreSQL and not in Redis, because it must never go back to zero.
 */
@Service
public class FenceService {

    public static final class StaleOwnerException extends RuntimeException {
        StaleOwnerException(String resource, long mine, long current) {
            super("lost ownership of " + resource + ": my token is " + mine + ", the newest is " + current);
        }
    }

    private final JdbcTemplate db;

    public FenceService(JdbcTemplate db) {
        this.db = db;
    }

    public long take(String resource, String holder) {
        return db.queryForObject("""
                INSERT INTO fence (resource, token, holder) VALUES (?, 1, ?)
                ON CONFLICT (resource) DO UPDATE SET token = fence.token + 1, holder = excluded.holder
                RETURNING token""", Long.class, resource, holder);
    }

    /** Call inside the transaction that writes. FOR SHARE makes a new owner wait until that transaction is over. */
    public void check(String resource, long token) {
        List<Long> current = db.queryForList("SELECT token FROM fence WHERE resource = ? FOR SHARE", Long.class, resource);
        if (current.isEmpty() || current.getFirst() != token) {
            throw new StaleOwnerException(resource, token, current.isEmpty() ? 0 : current.getFirst());
        }
    }
}
