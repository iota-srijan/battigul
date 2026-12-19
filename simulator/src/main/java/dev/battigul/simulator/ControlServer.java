package dev.battigul.simulator;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;

/** Lets the map page (or curl) break and repair things: POST /cut/S1-F2, POST /repair/S1-F2, POST /storm, GET /state. */
final class ControlServer {

    private final CitySimulator city;
    private final Random random = new Random();

    ControlServer(CitySimulator city) {
        this.city = city;
    }

    void start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    private void handle(HttpExchange x) throws IOException {
        String[] path = x.getRequestURI().getPath().split("/");
        String command = path.length > 1 ? path[1] : "";
        int status = 200;
        try {
            if (x.getRequestMethod().equals("POST")) {
                switch (command) {
                    case "cut" -> city.cut(path[2]);
                    case "repair" -> city.repair(path[2]);
                    case "storm" -> storm();
                    default -> status = 404;
                }
            }
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            status = 400;
        }
        byte[] body = Api.JSON.writeValueAsString(Map.of("broken", city.world().broken())).getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, body.length);
        x.getResponseBody().write(body);
        x.close();
    }

    /** One feeder and a few single transformers fail at the same time. */
    private void storm() {
        List<String> nodes = city.world().grid().nodes().stream().map(n -> n.id()).toList();
        List<String> feeders = nodes.stream().filter(id -> id.split("-").length == 2).toList();
        List<String> transformers = nodes.stream().filter(id -> id.split("-").length == 3).toList();
        city.cut(feeders.get(random.nextInt(feeders.size())));
        for (int i = 0; i < 3; i++) {
            city.cut(transformers.get(random.nextInt(transformers.size())));
        }
    }
}
