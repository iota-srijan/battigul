package dev.battigul.devinfra;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** A real PostgreSQL 18 that comes from a Maven artifact. User {@code postgres}, no password, local only. */
public final class DevPostgres implements AutoCloseable {

    private final EmbeddedPostgres server;

    private DevPostgres(EmbeddedPostgres server) {
        this.server = server;
    }

    /** @param port 0 picks a free one */
    public static DevPostgres start(int port, Path dataDir) throws IOException, SQLException {
        Files.createDirectories(dataDir);
        EmbeddedPostgres pg = EmbeddedPostgres.builder()
                .setPort(port)
                .setDataDirectory(dataDir)
                .setCleanDataDirectory(false)
                .setServerConfig("max_connections", "200")
                .start();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("select 1 from pg_database where datname = 'battigul'")) {
            if (!rs.next()) {
                try (Statement create = c.createStatement()) {
                    create.execute("create database battigul");
                }
            }
        }
        return new DevPostgres(pg);
    }

    public String jdbcUrl() {
        return "jdbc:postgresql://localhost:" + server.getPort() + "/battigul";
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
