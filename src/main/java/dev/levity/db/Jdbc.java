package dev.levity.db;

import dev.levity.core.DomainException;
import dev.levity.core.ErrorCode;
import dev.levity.core.Tx;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class Jdbc {
    private Jdbc() {
    }

    /**
     * timestamptz is an instant. PgJDBC does not map it to Instant directly, so it is read as
     * OffsetDateTime and converted; Jackson writes the ISO-8601 string.
     * Null stays null, so nullable columns do not need a branch here.
     */
    public static Instant instant(ResultSet rows, int column) throws SQLException {
        OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** Same read as {@link #instant(ResultSet, int)}, by column label. */
    public static Instant instant(ResultSet rows, String column) throws SQLException {
        OffsetDateTime value = rows.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    public static Connection connection(Tx tx) {
        if (tx instanceof JdbcTx jdbcTx) {
            return jdbcTx.connection();
        }
        throw new IllegalStateException("Tx was not opened by UnitOfWork");
    }

    @FunctionalInterface
    public interface RowReader<T> {
        T read(ResultSet rows) throws SQLException;
    }

    public static <T> List<T> query(Tx tx, String sql, RowReader<T> reader, Object... params) {
        Connection connection = connection(tx);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> mapped = new ArrayList<>();
                while (rows.next()) {
                    mapped.add(reader.read(rows));
                }
                return mapped;
            }
        } catch (SQLException ex) {
            throw translate(ex);
        }
    }

    public static <T> Optional<T> queryOne(Tx tx, String sql, RowReader<T> reader, Object... params) {
        List<T> mapped = query(tx, sql, reader, params);
        if (mapped.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(mapped.getFirst());
    }

    public static int update(Tx tx, String sql, Object... params) {
        Connection connection = connection(tx);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            return statement.executeUpdate();
        } catch (SQLException ex) {
            throw translate(ex);
        }
    }

    public static <T> List<T> updateReturning(Tx tx, String sql, RowReader<T> reader, Object... params) {
        Connection connection = connection(tx);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> mapped = new ArrayList<>();
                while (rows.next()) {
                    mapped.add(reader.read(rows));
                }
                return mapped;
            }
        } catch (SQLException ex) {
            throw translate(ex);
        }
    }

    private static void bind(PreparedStatement statement, Object[] params) throws SQLException {
        for (int index = 0; index < params.length; index++) {
            Object param = params[index];
            if (param instanceof String[] strings) {
                statement.setArray(index + 1, statement.getConnection().createArrayOf("varchar", strings));
            } else if (param instanceof UUID[] identifiers) {
                statement.setArray(index + 1, statement.getConnection().createArrayOf("uuid", identifiers));
            } else if (param instanceof Double[] numbers) {
                statement.setArray(index + 1, statement.getConnection().createArrayOf("float8", numbers));
            } else if (param instanceof Instant instant) {
                // PgJDBC has no Instant mapping; OffsetDateTime in UTC binds as timestamptz.
                statement.setObject(index + 1, instant.atOffset(ZoneOffset.UTC));
            } else {
                statement.setObject(index + 1, param);
            }
        }
    }

    public static RuntimeException translate(SQLException ex) {
        String state = ex.getSQLState();
        if ("23505".equals(state)) {
            return DomainException.reason(ErrorCode.CONFLICT, "UNIQUE");
        }
        if ("55P03".equals(state)) {
            return DomainException.of(ErrorCode.BUSY);
        }
        return new UncheckedSqlException(ex);
    }

    public static final class UncheckedSqlException extends RuntimeException {
        public UncheckedSqlException(SQLException cause) {
            super(cause);
        }
    }
}
