package dev.battigul.app.notify;

import dev.battigul.core.grid.NodeKind;
import dev.battigul.core.outage.OutageEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tells homes about a power cut, once. Kafka may deliver an event twice, so "once" comes from the primary key of the
 * notification table and not from hoping. Sending is simulated: a row in the table stands for an SMS.
 */
@Component
public class Notifier {

    private static final Logger log = LoggerFactory.getLogger(Notifier.class);

    /** The outage itself and every smaller outage that was merged into it, at any depth. */
    private static final String FAMILY = """
            WITH RECURSIVE family AS (
                SELECT id FROM outage WHERE id = ?
                UNION ALL
                SELECT o.id FROM outage o JOIN family f ON o.parent_outage_id = f.id)
            """;

    private final JdbcTemplate db;

    Notifier(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public void on(OutageEvent event) {
        int told = switch (event.type()) {
            case CONFIRMED -> tellAboutCut(event);
            case RESTORED -> tellAboutRepair(event);
            default -> 0;
        };
        if (told > 0) {
            log.info("outage {} {}: told {} homes", event.outageId(), event.type(), told);
        }
    }

    /** Homes already told about a part of this outage are not told again, and a merged outage stays quiet. */
    private int tellAboutCut(OutageEvent e) {
        return db.update(FAMILY + """
                INSERT INTO notification (outage_id, home_id, kind, sent_at)
                SELECT o.id, h.id, 'POWER_CUT', now()
                FROM outage o JOIN home h ON h.%s = o.node_id
                WHERE o.id = ? AND o.status <> 'MERGED' AND NOT h.disconnected
                  AND NOT EXISTS (SELECT 1 FROM notification n JOIN family f ON n.outage_id = f.id
                                  WHERE n.home_id = h.id AND n.kind = 'POWER_CUT')
                ON CONFLICT DO NOTHING""".formatted(column(e.level())), e.outageId(), e.outageId());
    }

    private int tellAboutRepair(OutageEvent e) {
        return db.update(FAMILY + """
                INSERT INTO notification (outage_id, home_id, kind, sent_at)
                SELECT DISTINCT ?::bigint, n.home_id, 'REPAIRED', now()
                FROM notification n JOIN family f ON n.outage_id = f.id WHERE n.kind = 'POWER_CUT'
                ON CONFLICT DO NOTHING""", e.outageId(), e.outageId());
    }

    private static String column(NodeKind level) {
        return switch (level) {
            case SUBSTATION -> "substation_id";
            case FEEDER -> "feeder_id";
            case TRANSFORMER -> "transformer_id";
        };
    }
}
