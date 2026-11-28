package dev.levity.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Two transactions consume the same invite. The UPDATE ... WHERE current_uses &lt; max_uses is the quota lock.
 * Volume is one invite, not a production-sized board.
 */
class InviteConcurrencyIT {
    @Test
    void onlyOneAcceptConsumesTheLastUse() throws Exception {
        if (!dockerUp()) {
            fail("Postgres is required. Docker is not available, so this check fails instead of being skipped.");
        }
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration").load().migrate();
            UUID userId = UUID.randomUUID();
            UUID workspaceId = UUID.randomUUID();
            UUID token = UUID.randomUUID();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                connection.createStatement().execute("INSERT INTO users (id, username, password) VALUES ('" + userId + "', 'ada', 'x')");
                connection.createStatement().execute("INSERT INTO workspaces (id, name, created_by) VALUES ('" + workspaceId + "', 'home', '" + userId + "')");
                connection.createStatement().execute("INSERT INTO workspace_invites (id, workspace_id, token, created_by, max_uses) VALUES ('"
                        + UUID.randomUUID() + "', '" + workspaceId + "', '" + token + "', '" + userId + "', 1)");
            }
            AtomicInteger wins = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            Thread left = consumer(postgres, token, userId, start, wins);
            Thread right = consumer(postgres, token, userId, start, wins);
            left.start();
            right.start();
            start.countDown();
            left.join();
            right.join();
            assertEquals(1, wins.get());
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 PreparedStatement statement = connection.prepareStatement("SELECT current_uses FROM workspace_invites WHERE token = ?")) {
                statement.setObject(1, token);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    assertEquals(1, rows.getInt(1));
                }
            }
        }
    }

    private static Thread consumer(PostgreSQLContainer<?> postgres, UUID token, UUID userId, CountDownLatch start, AtomicInteger wins) {
        return new Thread(() -> {
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                connection.setAutoCommit(false);
                start.await();
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE workspace_invites SET current_uses = current_uses + 1
                        WHERE token = ? AND current_uses < max_uses
                        RETURNING id
                        """)) {
                    statement.setObject(1, token);
                    try (ResultSet rows = statement.executeQuery()) {
                        if (rows.next()) {
                            try (PreparedStatement ledger = connection.prepareStatement(
                                    "INSERT INTO invite_redemptions (id, invite_id, user_id) VALUES (?, ?, ?)")) {
                                ledger.setObject(1, UUID.randomUUID());
                                ledger.setObject(2, rows.getObject(1));
                                ledger.setObject(3, userId);
                                ledger.execute();
                            }
                            connection.commit();
                            wins.incrementAndGet();
                        } else {
                            connection.rollback();
                        }
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    private static boolean dockerUp() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable ex) {
            return false;
        }
    }
}
