package dev.battigul.app.status;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.RedisSafely;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Cache-aside for the area status, in three modes so the difference can be measured:
 *
 * <ul>
 *   <li>OFF: every visitor asks PostgreSQL.</li>
 *   <li>NAIVE: look in Redis, load on a miss, save with an expiry. When the entry expires while thousands are
 *       refreshing, all of them miss together and hit PostgreSQL at once: a cache stampede.</li>
 *   <li>PROTECTED: entries carry their own "fresh until" time and outlive it in Redis. The first visitor who finds an
 *       old entry refreshes it; everyone else gets the slightly old answer immediately.</li>
 * </ul>
 */
@Component
public class AreaStatusCache {

    record Entry(long freshUntil, AreaStatus status) {
    }

    private static final Duration REFRESH_LOCK = Duration.ofSeconds(3);
    private static final int WAIT_STEPS = 20;
    private static final long WAIT_STEP_MILLIS = 15;

    private final RedisSafely redis;
    private final AreaStatusLoader loader;
    private final JsonMapper json;
    private final Clock clock;
    private final BattiGulProperties.Cache settings;
    private final ConcurrentHashMap<String, CompletableFuture<AreaStatus>> loading = new ConcurrentHashMap<>();

    AreaStatusCache(RedisSafely redis, AreaStatusLoader loader, JsonMapper json, Clock clock, BattiGulProperties props) {
        this.redis = redis;
        this.loader = loader;
        this.json = json;
        this.clock = clock;
        this.settings = props.cache();
    }

    public AreaStatus get(String transformerId) {
        return switch (settings.mode()) {
            case OFF -> loader.load(transformerId);
            case NAIVE -> naive(transformerId);
            case PROTECTED -> guarded(transformerId);
        };
    }

    private AreaStatus naive(String id) {
        Entry entry = read(id);
        if (entry != null) {
            return entry.status();
        }
        AreaStatus status = loader.load(id);
        write(status, settings.fresh());
        return status;
    }

    private AreaStatus guarded(String id) {
        Entry entry = read(id);
        if (entry == null) {
            return oncePerServer(id);
        }
        if (clock.millis() > entry.freshUntil() && lock(id)) {
            AreaStatus status = loader.load(id);
            write(status, keep());
            return status;
        }
        return entry.status();
    }

    /** Nothing cached at all. Requests on this server share one load; servers take turns through a Redis lock. */
    private AreaStatus oncePerServer(String id) {
        CompletableFuture<AreaStatus> mine = new CompletableFuture<>();
        CompletableFuture<AreaStatus> running = loading.putIfAbsent(id, mine);
        if (running != null) {
            try {
                return running.join();
            } catch (CompletionException e) {
                return loader.load(id);
            }
        }
        try {
            AreaStatus status = oncePerCluster(id);
            mine.complete(status);
            return status;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            loading.remove(id);
        }
    }

    private AreaStatus oncePerCluster(String id) {
        if (!lock(id)) {
            for (int i = 0; i < WAIT_STEPS; i++) {
                pause();
                Entry entry = read(id);
                if (entry != null) {
                    return entry.status();
                }
            }
        }
        AreaStatus status = loader.load(id); // we hold the lock, or the holder is too slow to wait for
        write(status, keep());
        return status;
    }

    /** An outage changed. Areas someone is watching get the new answer now; the others are loaded when asked for. */
    public void outageChanged(String transformerId) {
        if (settings.mode() == BattiGulProperties.Cache.Mode.OFF) {
            return;
        }
        if (settings.mode() == BattiGulProperties.Cache.Mode.NAIVE) {
            redis.tell(r -> r.delete(key(transformerId)));
            return;
        }
        if (redis.call(r -> Boolean.TRUE.equals(r.hasKey(key(transformerId))), () -> false)) {
            write(loader.load(transformerId), keep());
        }
    }

    private Entry read(String id) {
        String text = redis.call(r -> r.opsForValue().get(key(id)), () -> null);
        return text == null ? null : json.readValue(text, Entry.class);
    }

    private void write(AreaStatus status, Duration expiry) {
        String text = json.writeValueAsString(new Entry(clock.millis() + settings.fresh().toMillis(), status));
        redis.tell(r -> r.opsForValue().set(key(status.transformerId()), text, expiry));
    }

    /** True for one caller at a time. It expires by itself, and a lost lock only means one extra load. */
    private boolean lock(String id) {
        return redis.call(r -> Boolean.TRUE.equals(
                r.opsForValue().setIfAbsent("refreshing:" + id, UUID.randomUUID().toString(),
                        settings.fresh().compareTo(REFRESH_LOCK) < 0 ? settings.fresh() : REFRESH_LOCK)), () -> true);
    }

    /** A random extra, so entries saved together do not all disappear together. */
    private Duration keep() {
        return settings.keep().plusMillis(ThreadLocalRandom.current().nextLong(settings.keep().toMillis() / 5 + 1));
    }

    private static void pause() {
        try {
            Thread.sleep(WAIT_STEP_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String key(String id) {
        return "status:" + id;
    }
}
