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

    private static final String TIMEOUTS = "SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "'; "
            + "SET LOCAL idle_in_transaction_session_timeout = '" + IDLE_TX_TIMEOUT + "'; "
            + "SET LOCAL statement_timeout = '5s'";
    private static final String READ_COMMITTED = "SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ WRITE; " + TIMEOUTS;
    private static final String REPEATABLE_READ_RO = "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY; " + TIMEOUTS;

    /**
     * One round trip per transaction for all of its settings. PgJDBC sends the statements of one execute()
     * in a single flush, after the implicit BEGIN.
     * Everything is transaction-scoped (SET TRANSACTION / SET LOCAL), so it is safe behind PgBouncer in transaction mode
     * and leaves nothing for Agroal to reset. Connection.setTransactionIsolation / setReadOnly are not used on purpose:
     * each sent SET SESSION CHARACTERISTICS, and Agroal sent another one to undo it when the connection went back,
     * which with the three separate SET LOCAL made 5 round trips before the first real query (docs/load/RESULTS.md).
     */
    private static void applyIsolation(Connection connection, Isolation isolation) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(isolation == Isolation.REPEATABLE_READ_RO ? REPEATABLE_READ_RO : READ_COMMITTED);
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
