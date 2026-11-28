package dev.levity.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class MigrationRoundTripIT {
    @Test
    void undoAndReapplyInviteLedger() throws Exception {
        if (!dockerUp()) {
            fail("Postgres is required. Docker is not available, so this check fails instead of being skipped.");
        }
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway flyway = Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration")
                    .load();
            flyway.migrate();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement()) {
                statement.execute(Files.readString(java.nio.file.Path.of("src/main/resources/db/undo/U3__idempotency_receipts.sql")));
                statement.execute(Files.readString(java.nio.file.Path.of("src/main/resources/db/undo/U2__invite_redemptions.sql")));
                statement.execute("DELETE FROM flyway_schema_history WHERE version IN ('2', '3')");
            }
            flyway.migrate();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT to_regclass('public.invite_redemptions')")) {
                rows.next();
                assertTrue(rows.getString(1) != null);
            }
        }
    }

    private static boolean dockerUp() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable ex) {
            return false;
        }
    }
}
