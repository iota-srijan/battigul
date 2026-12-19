package dev.battigul.app;

import dev.battigul.core.grid.Home;
import dev.battigul.core.signal.SignalType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** One BattiGul server in its own operating system process, so a test can really kill it. */
final class AppProcess {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();

    private final Process process;
    private final String url;

    private AppProcess(Process process, String url) {
        this.process = process;
        this.url = url;
    }

    static AppProcess start(String name, int port, List<String> args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), BattiGulApplication.class.getName(),
                "--server.port=" + port, "--battigul.instance-id=" + name, "--spring.profiles.active=fast"));
        command.addAll(args);
        File log = new File("target/" + name + ".log");
        AppProcess app = new AppProcess(new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start(),
                "http://localhost:" + port);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!app.isHealthy()) {
            if (!app.process.isAlive() || System.nanoTime() > deadline) {
                throw new IllegalStateException(name + " did not start, see " + log.getAbsolutePath());
            }
            Thread.sleep(200);
        }
        return app;
    }

    private boolean isHealthy() {
        try {
            return get("/actuator/health").get("status").asString().equals("UP");
        } catch (Exception e) {
            return false;
        }
    }

    /** Like pulling the plug: no shutdown code runs. */
    void kill() throws InterruptedException {
        process.destroyForcibly().waitFor();
    }

    JsonNode get(String path) throws IOException, InterruptedException {
        return JSON.readTree(HTTP.send(HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString()).body());
    }

    HttpResponse<String> post(String path, Object body, String client) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json").header("X-Client-Id", client)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    void signals(SignalType type, Collection<Home> homes, Instant at) throws IOException, InterruptedException {
        List<Map<String, Object>> batch = homes.stream().filter(Home::metered).map(h -> Map.<String, Object>of(
                "eventId", UUID.randomUUID().toString(), "homeId", h.id(), "type", type.name(), "occurredAt", at.toString())).toList();
        int status = post("/api/meters/signals", batch, "meters").statusCode();
        if (status != 202) {
            throw new IOException("signals were refused with status " + status);
        }
    }

    /** Returns the outcome, e.g. ACCEPTED. */
    String report(String homeId, String kind) throws IOException, InterruptedException {
        return JSON.readTree(post("/api/reports", Map.of("homeId", homeId, "kind", kind), homeId).body()).get("outcome").asString();
    }
}
