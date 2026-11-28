package dev.levity.db;

import dev.levity.core.Tx;

import java.sql.Connection;

final class JdbcTx implements Tx {
    private final Connection connection;
    private boolean open = true;

    JdbcTx(Connection connection) {
        this.connection = connection;
    }

    Connection connection() {
        if (!open) {
            throw new IllegalStateException("transaction is closed");
        }
        return connection;
    }

    void close() {
        open = false;
    }
}
