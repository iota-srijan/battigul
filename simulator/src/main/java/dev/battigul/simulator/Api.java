package dev.battigul.simulator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Talks to BattiGul. With several servers it takes turns, and moves on to the next one when a server is down. */
final class Api {

    record MeterSignal(String eventId, String homeId, String type, Instant occurredAt, Integer voltage) {
    }

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
    private final List<String> servers;
    private final AtomicInteger next = new AtomicInteger();

    Api(List<String> servers) {
        this.servers = servers;
    }

    /** Keeps trying until a server says it stored the signals. A signal sent twice does no harm. */
    void sendSignals(List<MeterSignal> batch) throws InterruptedException {
        String body = JSON.writeValueAsString(batch);
        while (true) {
            for (int i = 0; i < servers.size(); i++) {
                if (tryOnce("POST", nextServer() + "/api/meters/signals", body, null) / 100 == 2) {
                    return;
                }
            }
            Thread.sleep(300);
        }
    }

    void report(String homeId, boolean powerBack) {
        String body = JSON.writeValueAsString(java.util.Map.of("homeId", homeId, "kind", powerBack ? "POWER_BACK" : "NO_POWER"));
        for (int i = 0; i < servers.size(); i++) {
            if (tryOnce("POST", nextServer() + "/api/reports", body, homeId) > 0) {
                return;
            }
        }
    }

    boolean completeJob(String crewId) {
        return tryOnce("POST", nextServer() + "/api/crews/" + crewId + "/complete", "", null) == 200;
    }

    JsonNode get(String path) throws IOException, InterruptedException {
        IOException last = null;
        for (int i = 0; i < servers.size(); i++) {
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(nextServer() + path))
                        .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return JSON.readTree(r.body());
                }
                last = new IOException("status " + r.statusCode() + " for " + path);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last;
    }

    /** Returns the HTTP status, or 0 when the server could not be reached. */
    private int tryOnce(String method, String url, String body, String clientId) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
            if (clientId != null) {
                request.header("X-Client-Id", clientId);
            }
            return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }

    private String nextServer() {
        return servers.get(Math.floorMod(next.getAndIncrement(), servers.size()));
    }
}
