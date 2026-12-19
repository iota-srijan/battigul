package dev.battigul.devinfra;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

/** Starts everything BattiGul needs on this machine. Keep it running in its own window; Ctrl+C stops it all. */
public final class DevInfra {

    public static final int POSTGRES_PORT = 54340;
    public static final int KAFKA_PORT = 19092;
    public static final int REDIS_PORT = 16379;

    /** Optional arguments: data folder, and a number added to every port to run a second, separate set. */
    public static void main(String[] args) throws Exception {
        // Outside the project on purpose: synced folders such as OneDrive corrupt live database files.
        Path data = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/.battigul/data").toAbsolutePath();
        int offset = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        DevPostgres postgres = DevPostgres.start(POSTGRES_PORT + offset, data.resolve("postgres"));
        System.out.println("PostgreSQL  " + postgres.jdbcUrl() + "  (user postgres, no password)");
        DevKafka kafka = DevKafka.start(KAFKA_PORT + offset, KAFKA_PORT + offset + 1, data.resolve("kafka"));
        System.out.println("Kafka       " + kafka.bootstrap());
        DevRedis redis = DevRedis.start(REDIS_PORT + offset);
        System.out.println("Redis       localhost:" + redis.port());
        System.out.println("Data folder " + data + ". Ready. Press Ctrl+C to stop.");

        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            redis.close();
            kafka.close();
            try {
                postgres.close();
            } catch (Exception ignored) {
                // shutting down anyway
            }
            stop.countDown();
        }));
        stop.await();
    }

    private DevInfra() {
    }
}
