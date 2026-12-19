package dev.battigul.app.outage;

import dev.battigul.app.kafka.EventPublisher;
import dev.battigul.app.kafka.EventPublisher.Message;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * Transactional outbox. Saving to PostgreSQL and sending to Kafka cannot be one transaction: a crash between the two
 * would lose the message or announce something that never happened. So the message is saved in the same transaction
 * as the change, and {@link OutboxRelay} sends it afterwards, again and again until Kafka has it.
 */
@Component
public class Outbox {

    private static final int BATCH = 500;

    private final JdbcTemplate db;
    private final EventPublisher kafka;

    Outbox(JdbcTemplate db, EventPublisher kafka) {
        this.db = db;
        this.kafka = kafka;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void add(Collection<Message> messages) {
        db.batchUpdate("INSERT INTO outbox (topic, partition_no, key, payload) VALUES (?, ?, ?, ?)", messages, BATCH, (ps, m) -> {
            ps.setString(1, m.topic());
            ps.setObject(2, m.partition(), java.sql.Types.INTEGER);
            ps.setString(3, m.key());
            ps.setBytes(4, m.payload());
        });
    }

    private record Saved(long id, Message message) {
    }

    /** Sends the oldest messages. Only one server relays at a time, otherwise two could overtake each other. */
    @Transactional
    public int relay() {
        if (!Boolean.TRUE.equals(db.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended('outbox-relay', 0))", Boolean.class))) {
            return 0;
        }
        List<Saved> batch = db.query("SELECT id, topic, partition_no, key, payload FROM outbox ORDER BY id LIMIT " + BATCH,
                (rs, i) -> new Saved(rs.getLong("id"), new Message(rs.getString("topic"),
                        rs.getObject("partition_no", Integer.class), rs.getString("key"), rs.getBytes("payload"))));
        if (!batch.isEmpty()) {
            kafka.sendAll(batch.stream().map(Saved::message).toList());
            db.batchUpdate("DELETE FROM outbox WHERE id = ?", batch, BATCH, (ps, s) -> ps.setLong(1, s.id()));
        }
        return batch.size();
    }
}
