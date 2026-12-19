package dev.battigul.app.kafka;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.core.signal.Signal;
import dev.battigul.core.signal.SignalCodec;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

@Component
public class EventPublisher {

    /** @param partition null lets Kafka choose by key */
    public record Message(String topic, Integer partition, String key, byte[] payload) {
    }

    private final KafkaProducer<String, byte[]> producer;
    private final Topics topics;

    EventPublisher(BattiGulProperties props, Topics topics) {
        this.topics = topics;
        this.producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, props.kafka(),
                ProducerConfig.ACKS_CONFIG, "all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true, // a retry inside the producer never duplicates or reorders
                ProducerConfig.LINGER_MS_CONFIG, 5,
                ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4",
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 15_000,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5_000,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000),
                new StringSerializer(), new ByteArraySerializer());
    }

    public Message signalMessage(String feederId, Signal signal) {
        return new Message(Topics.SIGNALS, topics.partitionOf(feederId), feederId, SignalCodec.encode(signal));
    }

    /** Returns only after Kafka has stored every message. Throws if even one was not stored. */
    public void sendAll(Collection<Message> messages) {
        List<Future<RecordMetadata>> pending = new ArrayList<>(messages.size());
        for (Message m : messages) {
            pending.add(producer.send(new ProducerRecord<>(m.topic(), m.partition(), m.key(), m.payload())));
        }
        try {
            for (Future<RecordMetadata> f : pending) {
                f.get();
            }
        } catch (ExecutionException e) {
            throw new IllegalStateException("Kafka did not accept a message", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while sending", e);
        }
    }

    @PreDestroy
    void close() {
        producer.close();
    }
}
