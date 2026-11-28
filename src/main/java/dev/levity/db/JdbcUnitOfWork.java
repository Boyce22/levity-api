package dev.levity.db;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Isolation;
import dev.levity.core.Tx;
import dev.levity.core.UnitOfWork;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.Function;

@ApplicationScoped
public final class JdbcUnitOfWork implements UnitOfWork {
    /** User-facing writes wait at most 3s for a row lock, then BUSY, instead of sitting until statement_timeout. */
    private static final String LOCK_TIMEOUT = "3s";
    /** A transaction that goes idle is aborted so a forgotten connection cannot pin a pool slot. */
    private static final String IDLE_TX_TIMEOUT = "10s";

    private final DataSource dataSource;

    @Inject
    public JdbcUnitOfWork(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public <T> T run(Function<Tx, T> work, Isolation isolation) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            applyIsolation(connection, isolation);
            JdbcTx tx = new JdbcTx(connection);
            try {
                T outcome = work.apply(tx);
                connection.commit();
                return outcome;
            } catch (RuntimeException ex) {
                rollbackQuietly(connection);
                throw ex;
            } finally {
                tx.close();
            }
        } catch (SQLException ex) {
            throw map(ex);
        }
    }

    private static void applyIsolation(Connection connection, Isolation isolation) throws SQLException {
        if (isolation == Isolation.REPEATABLE_READ_RO) {
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setReadOnly(true);
        } else {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setReadOnly(false);
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "'");
            statement.execute("SET LOCAL idle_in_transaction_session_timeout = '" + IDLE_TX_TIMEOUT + "'");
            statement.execute("SET LOCAL statement_timeout = '5s'");
        }
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // The original failure is the one the caller sees. A rollback error must not hide it.
        }
    }

    private static RuntimeException map(SQLException ex) {
        if ("55P03".equals(ex.getSQLState())) {
            return DomainException.of(ErrorCode.BUSY);
        }
        return new Jdbc.UncheckedSqlException(ex);
    }
}
