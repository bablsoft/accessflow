package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.proxy.internal.RoutingDataSourceResolver.Lease;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.util.DriverDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a real server does not do on demand; StreamedSelectIntegrationTest has the rest. */
class StreamedReadTest {

    private static final String SQL = "SELECT a FROM t WHERE b = ?";
    private static final SelectExecutionResult RESULT =
            new SelectExecutionResult(List.of(), List.of(), 0, false, Duration.ZERO);

    private final HikariDataSource pool = mock(HikariDataSource.class);
    private final Connection connection = mock(Connection.class);
    private final Connection other = mock(Connection.class);
    private final DatabaseMetaData metadata = mock(DatabaseMetaData.class);
    private final PreparedStatement statement = mock(PreparedStatement.class);
    private final ResultSet rows = mock(ResultSet.class);
    private final DriverDataSource source = mock(DriverDataSource.class);
    private final PreparedStatement kill = mock(PreparedStatement.class);

    @BeforeEach
    void setUp() throws SQLException {
        givenDriver("MySQL Connector/J");
        when(connection.getMetaData()).thenReturn(metadata);
        when(connection.prepareStatement(SQL)).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        var id = answering("7");
        when(connection.prepareStatement("SELECT CONNECTION_ID()")).thenReturn(id);
        givenServer(connection, "db-1:3306");
        when(pool.unwrap(DriverDataSource.class)).thenReturn(source);
        when(source.getConnection()).thenReturn(other);
        givenServer(other, "db-1:3306");
        when(other.prepareStatement("KILL ?")).thenReturn(kill);
    }

    private void givenDriver(String name) throws SQLException {
        when(metadata.getDriverName()).thenReturn(name);
    }

    private static void givenServer(Connection connection, String server) throws SQLException {
        var answer = answering(server);
        when(connection.prepareStatement(contains("@@hostname"))).thenReturn(answer);
    }

    private static PreparedStatement answering(String value) throws SQLException {
        var answer = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(rs.next()).thenReturn(true);
        when(rs.getString(1)).thenReturn(value);
        when(answer.executeQuery()).thenReturn(rs);
        return answer;
    }

    private SelectExecutionResult run(int maxRows, StreamedRead.Rows rows) throws SQLException {
        return StreamedRead.run(new Lease(connection, pool),
                new StreamedRead.Select(SQL, List.of("x"), maxRows, 1_000, 30), rows);
    }

    @ParameterizedTest
    @CsvSource({"MySQL Connector/J, -2147483648", "MySQL Connector Java, -2147483648", "MariaDB Connector/J, 1"})
    void eachDriverIsAskedForItsRowsInItsOwnWay(String driver, int fetchSize) throws SQLException {
        givenDriver(driver);

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(statement).setFetchSize(fetchSize);
        verify(statement).setQueryTimeout(30);
        verify(statement).setObject(1, "x");
        verify(statement).setMaxRows(12);
        var order = inOrder(rows, statement);
        order.verify(rows).close();
        order.verify(statement).close();
        verify(pool, never()).evictConnection(any());
    }

    @Test
    void anyOtherDriverGetsTheConfiguredFetchSizeAndNoExtraStatement() throws SQLException {
        givenDriver("PostgreSQL JDBC Driver");

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(statement).setFetchSize(1_000);
        verify(statement).setMaxRows(11);
        verify(connection, never()).prepareStatement(contains("CONNECTION_ID()"));
        verify(rows).close();
        verify(statement).close();
    }

    @Test
    void aReadWithoutALimitSetsNone() throws SQLException {
        run(0, rs -> RESULT);

        verify(statement, never()).setMaxRows(anyInt());
    }

    @Test
    void aTimeoutOfTheDriverGivesTheConnectionUpAndEndsItsSession() throws SQLException {
        when(statement.executeQuery()).thenThrow(new SQLTimeoutException("too long"));

        assertThatThrownBy(() -> run(11, rs -> RESULT)).hasMessage("too long");

        verify(connection).abort(any());
        verify(pool).evictConnection(connection);
        verify(statement, never()).close();
        verify(kill, timeout(5_000)).execute();
        verify(kill).setLong(1, 7L);
        verify(other).setNetworkTimeout(any(), anyInt());
        verify(pool, never()).getConnection();
    }

    @Test
    void aResultThatCannotBeReadToItsEndStandsAndTheConnectionDoesNot() throws SQLException {
        doThrow(new SQLException("lost")).when(rows).close();

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(pool).evictConnection(connection);
        verify(kill, timeout(5_000)).execute();
    }

    @Test
    void aConnectionThatCannotBeAbortedIsStillGivenUp() throws SQLException {
        doThrow(new SQLException("lost")).when(rows).close();
        doThrow(new SQLException("no")).when(connection).abort(any());

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(pool).evictConnection(connection);
    }

    /** A connection id says nothing on another server: it may be someone else's session there. */
    @ParameterizedTest
    @ValueSource(strings = {"db-2:3306", "db-1:3307"})
    void noSessionIsEndedOnAnotherServer(String server) throws SQLException {
        givenServer(other, server);
        doThrow(new SQLException("lost")).when(rows).close();

        run(11, rs -> RESULT);

        verify(other, timeout(5_000)).close();
        verify(other, never()).prepareStatement("KILL ?");
    }

    @Test
    void aServerThatDoesNotNameItsSessionIsStillRead() throws SQLException {
        when(connection.prepareStatement(contains("CONNECTION_ID()"))).thenThrow(new SQLException("unknown"));
        doThrow(new SQLException("lost")).when(rows).close();

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(pool).evictConnection(connection);
        verify(source, after(200).never()).getConnection();
    }

    @Test
    void aSessionThatCannotBeEndedFailsNothing() throws SQLException {
        when(kill.execute()).thenThrow(new SQLException("Unknown thread id: 7", "HY000", 1094));
        doThrow(new SQLException("lost")).when(rows).close();

        assertThat(run(11, rs -> RESULT)).isSameAs(RESULT);

        verify(other, timeout(5_000)).close();
    }

    @Test
    void anErrorWhileReadingIsPassedOnAsItIs() throws SQLException {
        var failure = new SQLException("division by zero", "22012");

        assertThatThrownBy(() -> run(11, rs -> {
            throw failure;
        })).isSameAs(failure);

        verify(statement).close();
        verify(pool, never()).evictConnection(any());
        verify(connection, never()).abort(any());
        verify(other, never()).prepareStatement(anyString());
    }
}
