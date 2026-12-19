package dev.battigul.app.live;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.RedisSafely;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Carries live events between servers with Redis Pub/Sub. One server handles an outage event, but the browsers that
 * care may be connected to any server.
 *
 * <p>Pub/Sub forgets: whoever is not listening right now misses the message. That is fine here, because the page also
 * reloads the status every few seconds. Anything that must not be lost goes through Kafka instead.
 */
@Component
public class LiveChannel {

    private static final Logger log = LoggerFactory.getLogger(LiveChannel.class);
    private static final String CHANNEL = "live-outages";
    private static final char SEPARATOR = '|';

    private final RedisSafely redis;
    private final LiveHub hub;
    private final RedisClient client;
    private StatefulRedisPubSubConnection<String, String> subscription;

    LiveChannel(RedisSafely redis, LiveHub hub, BattiGulProperties props) {
        this.redis = redis;
        this.hub = hub;
        this.client = RedisClient.create(RedisURI.builder().withHost(props.redis().host()).withPort(props.redis().port())
                .withTimeout(Duration.ofSeconds(1)).build());
    }

    /** Connects when Redis is there. After the first success the client reconnects and subscribes again by itself. */
    @Scheduled(fixedDelay = 2_000)
    synchronized void connect() {
        if (subscription != null) {
            return;
        }
        try {
            StatefulRedisPubSubConnection<String, String> connection = client.connectPubSub();
            connection.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String channel, String message) {
                    int cut = message.indexOf(SEPARATOR);
                    hub.publish(message.substring(0, cut), message.substring(cut + 1));
                }
            });
            connection.sync().subscribe(CHANNEL);
            subscription = connection;
        } catch (RuntimeException e) {
            log.warn("live channel is not connected yet: {}", e.getMessage());
        }
    }

    public void publish(String nodeId, String eventJson) {
        boolean sent = redis.call(r -> {
            r.convertAndSend(CHANNEL, nodeId + SEPARATOR + eventJson);
            return true;
        }, () -> false);
        if (!sent) {
            hub.publish(nodeId, eventJson); // at least the browsers on this server
        }
    }

    @PreDestroy
    synchronized void close() {
        if (subscription != null) {
            subscription.close();
        }
        client.shutdown(Duration.ZERO, Duration.ofSeconds(1));
    }
}
