package dev.battigul.app.status;

import dev.battigul.app.config.BattiGulProperties;
import dev.battigul.app.config.BattiGulProperties.Cache;
import dev.battigul.app.config.BattiGulProperties.Cache.Mode;
import dev.battigul.app.config.RedisSafely;
import dev.battigul.devinfra.DevRedis;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** 200 visitors at the same instant, with a status that takes 50 ms to work out. */
class CacheStampedeTest {

    static DevRedis server;
    static LettuceConnectionFactory connection;

    final AtomicInteger loads = new AtomicInteger();

    @BeforeAll
    static void start() throws Exception {
        server = DevRedis.start(29290);
        connection = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 29290));
        connection.afterPropertiesSet();
        connection.start();
    }

    @AfterAll
    static void stop() {
        connection.destroy();
        server.close();
    }

    AreaStatusCache cache(Mode mode, Duration fresh) {
        AreaStatusLoader slow = new AreaStatusLoader(null, null, new SimpleMeterRegistry()) {
            @Override
            public AreaStatus load(String transformerId) {
                loads.incrementAndGet();
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return new AreaStatus(transformerId, AreaStatus.State.OK, null, null, null, null, null, null, null, null, null, null);
            }
        };
        BattiGulProperties props = new BattiGulProperties("test", null, null, 1, null, 0, null, null,
                new Cache(mode, fresh, Duration.ofSeconds(30)), null);
        RedisSafely redis = new RedisSafely(new StringRedisTemplate(connection), new SimpleMeterRegistry());
        return new AreaStatusCache(redis, slow, JsonMapper.builder().build(), Clock.systemUTC(), props);
    }

    void visit(int visitors, List<AreaStatusCache> servers, String area) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(visitors);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> all = new ArrayList<>();
            for (int i = 0; i < visitors; i++) {
                AreaStatusCache server = servers.get(i % servers.size());
                all.add(pool.submit(() -> {
                    barrier.await();
                    assertThat(server.get(area).transformerId()).isEqualTo(area);
                    return null;
                }));
            }
            for (Future<?> f : all) {
                f.get();
            }
        }
    }

    @Test
    void aNaiveCacheLetsEveryoneThroughAtOnce() throws Exception {
        visit(200, List.of(cache(Mode.NAIVE, Duration.ofSeconds(5))), "naive");
        assertThat(loads.get()).isGreaterThan(50);
    }

    @Test
    void aProtectedCacheLoadsOnceOnAnEmptyCache() throws Exception {
        Duration fresh = Duration.ofSeconds(5);
        visit(200, List.of(cache(Mode.PROTECTED, fresh), cache(Mode.PROTECTED, fresh)), "cold"); // two servers
        assertThat(loads.get()).isEqualTo(1);
    }

    @Test
    void aProtectedCacheRefreshesOnceWhenTheEntryIsOld() throws Exception {
        List<AreaStatusCache> servers = List.of(cache(Mode.PROTECTED, Duration.ofSeconds(1)), cache(Mode.PROTECTED, Duration.ofSeconds(1)));
        servers.getFirst().get("old");
        Thread.sleep(1200);
        loads.set(0);
        visit(200, servers, "old");
        assertThat(loads.get()).isEqualTo(1);
    }
}
