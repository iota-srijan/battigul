package dev.battigul.app.kafka;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;

import java.util.Collection;

/** What a {@link ConsumerLoop} does with its records. One instance per thread, so it may keep state without locks. */
public interface RecordHandler {

    /** Handles a batch. Throwing means "give me the same batch again", so it must be safe to repeat. */
    void handle(ConsumerRecords<String, byte[]> records);

    /** Called after every poll, also when nothing arrived. */
    default void tick() {
    }

    default void assigned(Collection<TopicPartition> partitions, Consumer<String, byte[]> consumer) {
    }

    /** @param stillOwner false when the partitions were already given to someone else */
    default void removed(Collection<TopicPartition> partitions, boolean stillOwner) {
    }
}
