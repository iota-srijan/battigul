package dev.battigul.simulator;

import java.time.Duration;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Options options = new Options(args);
        switch (args.length > 0 && !args[0].startsWith("--") ? args[0] : "city") {
            case "city" -> city(options);
            case "stampede" -> StampedeTest.run(options);
            case "storm" -> StormTest.run(options);
            default -> System.out.println("commands: city (default), stampede, storm");
        }
    }

    private static void city(Options options) throws Exception {
        CitySimulator city = new CitySimulator(new World(options.city().build()), new Api(options.servers()), Trouble.REALISTIC,
                Duration.ofSeconds(options.number("heartbeat", 30)), Duration.ofSeconds(options.number("repair", 25)));
        city.start();
        int port = options.number("port", 8090);
        new ControlServer(city).start(port);
        System.out.println("City of " + options.city().totalHomes() + " homes is running. Break something:");
        System.out.println("  curl -X POST localhost:" + port + "/cut/S1-F2");
        System.out.println("  curl -X POST localhost:" + port + "/storm");
        Thread.currentThread().join();
    }
}
