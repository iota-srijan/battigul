package dev.battigul.devinfra;

import kafka.server.KafkaConfig;
import kafka.server.KafkaRaftServer;
import kafka.tools.StorageTool;
import org.apache.kafka.common.utils.Time;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * One real Kafka broker (KRaft mode, no ZooKeeper) inside this JVM. Good for development only: with a single broker
 * there is no replication, so a production cluster would use three or more brokers and replication factor 3.
 */
public final class DevKafka implements AutoCloseable {

    private final KafkaRaftServer server;
    private final int port;

    private DevKafka(KafkaRaftServer server, int port) {
        this.server = server;
        this.port = port;
    }

    public static DevKafka start(int port, int controllerPort, Path dataDir) throws IOException {
        Files.createDirectories(dataDir);
        Map<String, String> settings = Map.ofEntries(
                Map.entry("process.roles", "broker,controller"),
                Map.entry("node.id", "1"),
                Map.entry("controller.quorum.voters", "1@localhost:" + controllerPort),
                Map.entry("listeners", "PLAINTEXT://localhost:" + port + ",CONTROLLER://localhost:" + controllerPort),
                Map.entry("advertised.listeners", "PLAINTEXT://localhost:" + port),
                Map.entry("controller.listener.names", "CONTROLLER"),
                Map.entry("listener.security.protocol.map", "PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT"),
                Map.entry("log.dirs", dataDir.toString().replace('\\', '/')),
                Map.entry("offsets.topic.replication.factor", "1"),
                Map.entry("offsets.topic.num.partitions", "4"),
                Map.entry("transaction.state.log.replication.factor", "1"),
                Map.entry("transaction.state.log.min.isr", "1"),
                Map.entry("group.initial.rebalance.delay.ms", "0"),
                Map.entry("auto.create.topics.enable", "false"),
                // Kafka renames log files it deletes, which Windows refuses while they are open. Keep everything.
                Map.entry("log.cleaner.enable", "false"),
                Map.entry("log.retention.ms", "-1"));
        Properties props = new Properties();
        props.putAll(settings);

        if (!Files.exists(dataDir.resolve("meta.properties"))) {
            Path config = Files.createTempFile("battigul-kafka", ".properties");
            try (OutputStream out = Files.newOutputStream(config)) {
                props.store(out, null);
            }
            int exit = StorageTool.execute(new String[]{"format", "-t", "YmF0dGlndWwtZGV2LWtmaw", "-c", config.toString()},
                    new PrintStream(OutputStream.nullOutputStream()));
            Files.deleteIfExists(config);
            if (exit != 0) {
                throw new IOException("could not format the Kafka data folder " + dataDir);
            }
        }
        KafkaRaftServer server = new KafkaRaftServer(new KafkaConfig(props), Time.SYSTEM);
        server.startup();
        return new DevKafka(server, port);
    }

    public String bootstrap() {
        return "localhost:" + port;
    }

    @Override
    public void close() {
        server.shutdown();
        server.awaitShutdown();
    }
}
