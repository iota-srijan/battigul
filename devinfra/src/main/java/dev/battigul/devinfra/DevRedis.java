package dev.battigul.devinfra;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A real Redis server as a child process. Redis has no official Windows build, so on Windows it runs inside WSL and
 * is reached through localhost. Where it looks, in order:
 * <ol>
 *   <li>the command in the environment variable {@code BATTIGUL_REDIS_SERVER}</li>
 *   <li>{@code redis-server} on the PATH (inside WSL when on Windows)</li>
 *   <li>the copy unpacked by {@code scripts/redis-setup.sh} in {@code ~/.battigul/redis}</li>
 * </ol>
 */
public final class DevRedis implements AutoCloseable {

    private final int port;
    private Process process;

    private DevRedis(int port) {
        this.port = port;
    }

    public static DevRedis start(int port) throws IOException {
        DevRedis redis = new DevRedis(port);
        redis.startAgain();
        return redis;
    }

    /** Starts an empty server. Nothing is kept on disk, so a restart also proves we can rebuild what was in it. */
    public void startAgain() throws IOException {
        if (answers()) {
            throw new IOException("something already answers on Redis port " + port);
        }
        String args = " --port " + port + " --save '' --appendonly no --bind 127.0.0.1";
        String find = "exec $(command -v redis-server || echo \"$HOME/.battigul/redis/run.sh\")" + args;
        List<String> command = new ArrayList<>();
        String custom = System.getenv("BATTIGUL_REDIS_SERVER");
        if (custom != null) {
            command.addAll(List.of(custom, "--port", "" + port, "--save", "", "--appendonly", "no"));
        } else if (System.getProperty("os.name").startsWith("Windows")) {
            // the script goes in through stdin: wsl.exe would expand $(...) and quotes in an argument
            command.addAll(List.of("wsl", "--", "sh", "-s"));
        } else {
            command.addAll(List.of("sh", "-s"));
        }
        process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try (OutputStream in = process.getOutputStream()) {
            if (custom == null) {
                in.write((find + " </dev/null\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!answers()) {
            if (!process.isAlive() || System.nanoTime() > deadline) {
                throw new IOException("Redis did not start on port " + port
                        + ". Install it with 'sudo apt install redis-server' (inside WSL on Windows) or run scripts/redis-setup.sh");
            }
            pause(100);
        }
    }

    public int port() {
        return port;
    }

    /** Stops the server at once and loses its data, like a crash of a Redis without persistence. */
    public void crash() {
        try {
            send("SHUTDOWN NOSAVE");
        } catch (IOException expected) {
            // the connection drops because the server is gone
        }
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean answers() {
        try {
            return send("PING").startsWith("+PONG");
        } catch (IOException e) {
            return false;
        }
    }

    private String send(String command) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(1000);
            socket.getOutputStream().write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
            InputStream in = socket.getInputStream();
            byte[] answer = new byte[64];
            int n = in.read(answer);
            return n <= 0 ? "" : new String(answer, 0, n, StandardCharsets.UTF_8);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        crash();
    }
}
