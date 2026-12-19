package dev.battigul.app.kafka;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Template for every consumer. This class owns what is always the same (poll, handle, commit, retry, shut down);
 * the {@link RecordHandler} owns what differs.
 *
 * <p>Delivery is at-least-once: offsets are committed after the work is done, so a crash in between repeats a batch.
 */
public final class ConsumerLoop implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ConsumerLoop.class);
    private static final Duration POLL = Duration.ofMillis(100);

    private final String group;
    private final List<KafkaConsumer<String, byte[]>> consumers = new ArrayList<>();
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running = true;

    public ConsumerLoop(String bootstrap, String group, String topic, int threadCount, Duration sessionTimeout,
                        Supplier<RecordHandler> handlers) {
        this.group = group;
        for (int i = 0; i < threadCount; i++) {
            KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(Map.of(
                    ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                    ConsumerConfig.GROUP_ID_CONFIG, group,
                    ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                    ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                    ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 5000,
                    ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, (int) sessionTimeout.toMillis(),
                    ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, (int) sessionTimeout.toMillis() / 3),
                    new StringDeserializer(), new ByteArrayDeserializer());
            RecordHandler handler = handlers.get();
            consumers.add(consumer);
            threads.add(Thread.ofPlatform().name(group + "-" + i).start(() -> run(consumer, topic, handler)));
        }
    }

    private void run(KafkaConsumer<String, byte[]> consumer, String topic, RecordHandler handler) {
        try (consumer) {
            consumer.subscribe(List.of(topic), new ConsumerRebalanceListener() {
                @Override
                public void onPartitionsAssigned(Collection<TopicPartition> partitions) {
                    handler.assigned(partitions, consumer);
                }

                @Override
                public void onPartitionsRevoked(Collection<TopicPartition> partitions) {
                    handler.removed(partitions, true);
                }

                @Override
                public void onPartitionsLost(Collection<TopicPartition> partitions) {
                    handler.removed(partitions, false);
                }
            });
            while (running) {
                step(consumer, handler);
            }
        } catch (WakeupException stop) {
            // close() asked us to stop
        } catch (RuntimeException e) {
            log.error("{} stopped unexpectedly", group, e);
        }
    }

    private void step(Consumer<String, byte[]> consumer, RecordHandler handler) {
        ConsumerRecords<String, byte[]> records;
        try {
            records = consumer.poll(POLL);
        } catch (WakeupException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("{}: poll failed, trying again: {}", group, e.toString());
            rest();
            return;
        }
        try {
            if (!records.isEmpty()) {
                handler.handle(records);
            }
            handler.tick();
            if (!records.isEmpty()) {
                consumer.commitAsync();
            }
        } catch (WakeupException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("{}: a batch failed and will be repeated: {}", group, e.toString());
            for (TopicPartition p : records.partitions()) {
                if (consumer.assignment().contains(p)) {
                    consumer.seek(p, records.records(p).getFirst().offset());
                }
            }
            rest();
        }
    }

    private static void rest() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        consumers.forEach(KafkaConsumer::wakeup);
        for (Thread t : threads) {
            try {
                t.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
