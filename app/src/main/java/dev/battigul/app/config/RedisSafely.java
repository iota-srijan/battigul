package dev.battigul.app.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The only door to Redis. Every call says what to do when Redis is not there, so no feature can forget it.
 * After a failure, Redis is left alone for a second: a small circuit breaker, so a slow Redis cannot slow every request.
 */
@Component
public class RedisSafely {

    private static final Logger log = LoggerFactory.getLogger(RedisSafely.class);
    private static final long REST_NANOS = 1_000_000_000L;

    private final StringRedisTemplate redis;
    private final Counter failures;
    private final AtomicLong restUntil = new AtomicLong(System.nanoTime());

    public RedisSafely(StringRedisTemplate redis, MeterRegistry metrics) {
        this.redis = redis;
        this.failures = metrics.counter("battigul.redis.failures");
    }

    public <T> T call(Function<StringRedisTemplate, T> command, Supplier<T> withoutRedis) {
        if (System.nanoTime() - restUntil.get() >= 0) {
            try {
                return command.apply(redis);
            } catch (RuntimeException e) {
                failures.increment();
                restUntil.set(System.nanoTime() + REST_NANOS);
                log.warn("Redis failed, using the fallback: {}", e.getMessage());
            }
        }
        return withoutRedis.get();
    }

    /** For writes that only make things faster. Losing one is fine. */
    public void tell(Consumer<StringRedisTemplate> command) {
        call(r -> {
            command.accept(r);
            return null;
        }, () -> null);
    }
}
