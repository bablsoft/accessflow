package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Returns a pooled customer-database session to its defaults before a governed statement runs on it.
 *
 * <p>A pooled connection outlives the statement that used it, and a statement can change the
 * session: on PostgreSQL {@code SELECT set_config('search_path', …, false)} is an ordinary read, and
 * what an unqualified table name resolves to afterwards is decided by that setting, not by the name
 * the allow-list checked. Refusing the function by name would not close it — a SQL-text function can
 * call it — so the session is reset instead.
 *
 * <p>PostgreSQL only: {@code DISCARD ALL} restores every run-time setting, the session role, temporary
 * tables, advisory locks and prepared statements. The other dialects have no statement that does
 * the same; what a submitter can change there is listed in docs/07-security.md.
 */
@Component
@RequiredArgsConstructor
class PooledSessionReset {

    static final String POSTGRES_RESET = "DISCARD ALL";

    private final ProxySessionProperties properties;

    /**
     * Must run before the caller touches the connection: the reset also clears a read-only setting,
     * and {@code DISCARD ALL} cannot run inside a transaction.
     */
    void apply(Connection connection, DbType dbType, int timeoutSeconds) throws SQLException {
        if (dbType != DbType.POSTGRESQL || !properties.resetOnBorrow()) {
            return;
        }
        try (var statement = connection.prepareStatement(POSTGRES_RESET)) {
            statement.setQueryTimeout(timeoutSeconds);
            statement.execute();
        }
    }
}
