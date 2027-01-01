package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.proxy.internal.RoutingDataSourceResolver.Lease;
import com.zaxxer.hikari.util.DriverDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One read on a borrowed connection. The drivers of MySQL and MariaDB hand its rows over as they
 * arrive, so a cap on what is kept of them also limits what the driver holds (#1930).
 *
 * <p>Such a result has to be read to its end before the connection can be used again, and the
 * driver's own time limit may stop with the first row. So the time is kept here from then on, and a
 * read that has to be given up gives up its connection too.
 */
final class StreamedRead {

    private static final Logger log = LoggerFactory.getLogger(StreamedRead.class);

    /** MySQL Connector/J keeps every row in memory for any other value. */
    private static final int MYSQL_FETCH_SIZE = Integer.MIN_VALUE;
    /** How many rows MariaDB Connector/J holds. They arrive unasked, so it costs no round trip. */
    private static final int MARIADB_FETCH_SIZE = 1;
    /** How long rows nobody wants may keep arriving before the connection is given up instead. */
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(1);
    private static final Duration KILL_LIMIT = Duration.ofSeconds(10);
    private static final int NO_SUCH_THREAD = 1094;

    /** @param maxRows how many rows {@link Rows} reads at most, or 0 for no limit */
    record Select(String sql, List<Object> binds, int maxRows, int fetchSize, int timeoutSeconds) {
    }

    @FunctionalInterface
    interface Rows {
        SelectExecutionResult from(ResultSet rs) throws SQLException;
    }

    /** A connection id is only unique on its own server, and a pool's address may lead to several. */
    private record ServerSession(long id, String server) {
    }

    private final Lease lease;
    private final Select select;
    private ResultSet result;
    private volatile boolean aborted;

    private StreamedRead(Lease lease, Select select) {
        this.lease = lease;
        this.select = select;
    }

    /** By the driver and not the engine, as an uploaded one may be used with either server. */
    static SelectExecutionResult run(Lease lease, Select select, Rows rows) throws SQLException {
        var driver = String.valueOf(lease.connection().getMetaData().getDriverName());
        if (driver.startsWith("MySQL")) {
            return new StreamedRead(lease, select).stream(MYSQL_FETCH_SIZE, rows);
        }
        if (driver.startsWith("MariaDB")) {
            return new StreamedRead(lease, select).stream(MARIADB_FETCH_SIZE, rows);
        }
        try (var statement = lease.connection().prepareStatement(select.sql())) {
            configure(statement, select, select.fetchSize(), select.maxRows());
            try (var rs = statement.executeQuery()) {
                return rows.from(rs);
            }
        }
    }

    private SelectExecutionResult stream(int fetchSize, Rows rows) throws SQLException {
        var session = serverSession();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(select.timeoutSeconds());
        // One more than is read: MariaDB's driver takes in the rest of the result together with the
        // last row it may hand over, and to a MySQL server it does not send the limit.
        int maxRows = select.maxRows() == 0 ? 0 : select.maxRows() + 1;
        var statement = lease.connection().prepareStatement(select.sql());
        try {
            configure(statement, select, fetchSize, maxRows);
            result = statement.executeQuery();
            return read(rows, deadline);
        } catch (SQLTimeoutException ex) {
            // Before the first row MySQL's driver loses track of the result it has opened.
            abort();
            throw ex;
        } finally {
            finish(statement, session);
        }
    }

    private SelectExecutionResult read(Rows rows, long deadline) throws SQLException {
        var limit = new TimeLimit(deadline - System.nanoTime(), this::abort);
        try {
            return rows.from(result);
        } catch (SQLException | RuntimeException ex) {
            if (limit.stop()) {
                throw ex;
            }
            throw new SQLTimeoutException("The rows took longer than the statement timeout", ex);
        } finally {
            limit.stop();
        }
    }

    /**
     * What was read stands, whatever happens here. Closing the result takes in the other rows. Left to
     * the statement, MariaDB's driver would keep them all and MySQL's would not say that it failed.
     */
    private void finish(PreparedStatement statement, ServerSession session) {
        if (!aborted) {
            var limit = new TimeLimit(DRAIN_LIMIT.toNanos(), this::abort);
            try {
                if (result != null) {
                    result.close();
                }
                statement.close();
            } catch (SQLException ex) {
                log.debug("Could not read a result to its end: {}", ex.getMessage());
                abort();
            } finally {
                limit.stop();
            }
        }
        if (aborted) {
            lease.discard();
            if (session == null) {
                log.warn("An abandoned read may still run: the server did not name its session");
            } else {
                Thread.ofVirtual().name("stop-abandoned-read").start(() -> kill(session));
            }
        }
    }

    private void abort() {
        aborted = true;
        try {
            lease.connection().abort(Runnable::run);
        } catch (SQLException | RuntimeException ex) {
            log.debug("Could not abort a connection: {}", ex.getMessage());
        }
    }

    /**
     * {@code null} when the server does not say. The id is asked for by itself, as a proxy such as
     * ProxySQL answers only that exact statement with the id its own {@code KILL} understands.
     */
    private ServerSession serverSession() {
        try {
            var id = ask(lease.connection(), "SELECT CONNECTION_ID()");
            return new ServerSession(Long.parseLong(id), server(lease.connection()));
        } catch (SQLException | NumberFormatException ex) {
            log.debug("The server does not name its session: {}", ex.getMessage());
            return null;
        }
    }

    private String server(Connection connection) throws SQLException {
        return ask(connection, "SELECT CONCAT(@@hostname, ':', @@port)");
    }

    private String ask(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(select.timeoutSeconds());
            try (var rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Ends the session on the server, which notices a closed connection only when it next sends
     * something. A user may always end a session of their own. The connection for it is not the pool's:
     * waiting for a free one would let abandoned reads pile up just when the pool is busy.
     */
    private void kill(ServerSession session) {
        try (Connection other = lease.pool().unwrap(DriverDataSource.class).getConnection()) {
            other.setNetworkTimeout(Runnable::run, (int) KILL_LIMIT.toMillis());
            if (!Objects.equals(session.server(), server(other))) {
                log.warn("An abandoned read may still run on {}: the address now leads elsewhere",
                        session.server());
                return;
            }
            try (var statement = other.prepareStatement("KILL ?")) {
                statement.setLong(1, session.id());
                statement.execute();
            }
        } catch (SQLException ex) {
            if (ex.getErrorCode() != NO_SUCH_THREAD) {
                log.warn("An abandoned read may still run on {}: {}", session.server(), ex.getMessage());
            }
        }
    }

    private static void configure(PreparedStatement statement, Select select, int fetchSize,
                                  int maxRows) throws SQLException {
        statement.setQueryTimeout(select.timeoutSeconds());
        statement.setFetchSize(fetchSize);
        DefaultQueryExecutor.bind(statement, select.binds());
        if (maxRows > 0) {
            statement.setMaxRows(maxRows);
        }
    }

    /** Runs an action once the time is up, unless it is stopped before. */
    private static final class TimeLimit {

        private final CountDownLatch stopped = new CountDownLatch(1);
        private final Runnable action;
        private boolean reached;

        TimeLimit(long nanos, Runnable action) {
            this.action = action;
            Thread.ofVirtual().name("read-time-limit").start(() -> await(nanos));
        }

        private void await(long nanos) {
            try {
                if (!stopped.await(nanos, TimeUnit.NANOSECONDS)) {
                    reach();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        private synchronized void reach() {
            if (stopped.getCount() > 0) {
                reached = true;
                action.run();
            }
        }

        /** Whether that was in time. Once this returns, the action has run or never will. */
        synchronized boolean stop() {
            stopped.countDown();
            return !reached;
        }
    }
}
