package dev.battigul.app.dispatch;

import dev.battigul.app.config.RedisSafely;
import dev.battigul.app.outage.FenceService;
import dev.battigul.app.outage.OutageService.Ownership;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Picks one server for a job that only one should do, using a Redis lock with an expiry.
 *
 * <p>The lock alone is not safe: its owner can freeze past the expiry and then carry on. So each new owner also takes
 * a fencing token, and every write checks it. The lock saves work; the token protects the data.
 */
public final class Leadership {

    private static final Logger log = LoggerFactory.getLogger(Leadership.class);

    /** Extends the lock only if it is still mine. Two separate commands would leave a gap between check and extend. */
    private static final RedisScript<Long> EXTEND = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            return 0""", Long.class);
    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0""", Long.class);

    private enum Lock { MINE_ALREADY, MINE_NOW, TAKEN, NO_REDIS }

    private final String job;
    private final String instanceId;
    /** Random, so two servers started with the same name by mistake never share the lock. */
    private final String me = UUID.randomUUID().toString();
    private final Duration lease;
    private final RedisSafely redis;
    private final FenceService fence;
    private Ownership ownership;

    public Leadership(String job, String instanceId, Duration lease, RedisSafely redis, FenceService fence) {
        this.job = job;
        this.instanceId = instanceId;
        this.lease = lease;
        this.redis = redis;
        this.fence = fence;
    }

    /** Empty when another server has the job. Call it before every round of work. */
    public Optional<Ownership> tryLead() {
        Lock lock = redis.call(r -> {
            if (Long.valueOf(1).equals(r.execute(EXTEND, List.of(key()), me, "" + lease.toMillis()))) {
                return Lock.MINE_ALREADY;
            }
            return Boolean.TRUE.equals(r.opsForValue().setIfAbsent(key(), me, lease)) ? Lock.MINE_NOW : Lock.TAKEN;
        }, () -> Lock.NO_REDIS);

        switch (lock) {
            case TAKEN -> ownership = null;
            case MINE_ALREADY -> {
                if (ownership == null) {
                    ownership = newOwnership();
                }
            }
            case MINE_NOW -> {
                ownership = newOwnership();
                log.info("{} now runs {} with token {}", instanceId, job, ownership.token());
            }
            // Without Redis every server tries. The newest token wins each round, so it is wasteful but still correct.
            case NO_REDIS -> ownership = newOwnership();
        }
        return Optional.ofNullable(ownership);
    }

    /** The token turned out to be old: ask for a new one next time. */
    public void lost() {
        ownership = null;
    }

    public void release() {
        redis.tell(r -> r.execute(RELEASE, List.of(key()), me));
        ownership = null;
    }

    private Ownership newOwnership() {
        return new Ownership(job, fence.take(job, instanceId));
    }

    private String key() {
        return "lock:" + job;
    }
}
