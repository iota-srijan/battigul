package dev.battigul.app.kafka;

import dev.battigul.app.config.BattiGulProperties;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.errors.TopicExistsException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.zip.CRC32;

/** Topic names, and the rule that decides which partition a feeder lives in. */
@Component
public class Topics {

    /** Raw facts from meters, people and crews. Partitioned by feeder. */
    public static final String SIGNALS = "grid-signals";
    /** Messages nobody could read, kept for a person to look at. */
    public static final String DEAD_SIGNALS = "grid-signals-dead";
    /** What happened to outages. Partitioned by substation. */
    public static final String OUTAGE_EVENTS = "outage-events";

    private final int partitions;

    Topics(BattiGulProperties props) throws ExecutionException, InterruptedException {
        this.partitions = props.partitions();
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, props.kafka()))) {
            List<NewTopic> topics = List.of(
                    new NewTopic(SIGNALS, partitions, (short) 1),
                    new NewTopic(DEAD_SIGNALS, 1, (short) 1),
                    new NewTopic(OUTAGE_EVENTS, 4, (short) 1));
            for (var result : admin.createTopics(topics).values().values()) {
                try {
                    result.get();
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) {
                        throw e;
                    }
                }
            }
        }
    }

    /** Every signal of one feeder goes to one partition, so one thread sees them all, in order. */
    public int partitionOf(String feederId) {
        CRC32 crc = new CRC32();
        crc.update(feederId.getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % partitions);
    }
}
