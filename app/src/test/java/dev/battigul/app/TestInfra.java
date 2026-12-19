package dev.battigul.app;

import dev.battigul.devinfra.DevKafka;
import dev.battigul.devinfra.DevPostgres;
import dev.battigul.devinfra.DevRedis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Real PostgreSQL, Kafka and Redis with empty data, for one test class. */
public final class TestInfra implements AutoCloseable {

    public final DevPostgres postgres;
    public final DevKafka kafka;
    public final DevRedis redis;
    private final Path folder;

    private TestInfra(Path folder, DevPostgres postgres, DevKafka kafka, DevRedis redis) {
        this.folder = folder;
        this.postgres = postgres;
        this.kafka = kafka;
        this.redis = redis;
    }

    public static TestInfra start(int basePort) {
        try {
            Path folder = Files.createTempDirectory("battigul-test");
            return new TestInfra(folder, DevPostgres.start(0, folder.resolve("pg")),
                    DevKafka.start(basePort, basePort + 1, folder.resolve("kafka")), DevRedis.start(basePort + 2));
        } catch (Exception e) {
            throw new IllegalStateException("could not start the test infrastructure", e);
        }
    }

    /** Command line arguments that point an app at this infrastructure. */
    public List<String> appArgs() {
        return List.of(
                "--spring.datasource.url=" + postgres.jdbcUrl(),
                "--battigul.kafka=" + kafka.bootstrap(),
                "--battigul.redis.port=" + redis.port());
    }

    @Override
    public void close() throws IOException {
        redis.close();
        kafka.close();
        postgres.close();
        try (Stream<Path> files = Files.walk(folder)) {
            files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
        }
    }
}
