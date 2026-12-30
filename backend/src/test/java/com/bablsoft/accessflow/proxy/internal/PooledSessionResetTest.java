package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PooledSessionResetTest {

    private final Connection connection = mock(Connection.class);
    private final PreparedStatement statement = mock(PreparedStatement.class);

    @Test
    void resetIsOnUnlessTurnedOff() {
        assertThat(new ProxySessionProperties(null).resetOnBorrow()).isTrue();
        assertThat(new ProxySessionProperties(false).resetOnBorrow()).isFalse();
    }

    @Test
    void aPostgresSessionIsDiscardedBeforeUse() throws SQLException {
        when(connection.prepareStatement("DISCARD ALL")).thenReturn(statement);

        new PooledSessionReset(new ProxySessionProperties(null)).apply(connection, DbType.POSTGRESQL, 30);

        verify(statement).setQueryTimeout(30);
        verify(statement).execute();
        verify(statement).close();
    }

    @ParameterizedTest
    @EnumSource(value = DbType.class, names = "POSTGRESQL", mode = EnumSource.Mode.EXCLUDE)
    void otherDialectsAreLeftAlone(DbType dbType) throws SQLException {
        new PooledSessionReset(new ProxySessionProperties(null)).apply(connection, dbType, 30);

        verifyNoInteractions(connection);
    }

    @Test
    void nothingIsSentWhenTheResetIsTurnedOff() throws SQLException {
        new PooledSessionReset(new ProxySessionProperties(false)).apply(connection, DbType.POSTGRESQL, 30);

        verifyNoInteractions(connection);
    }

    @Test
    void aFailedResetIsNotSwallowed() throws SQLException {
        when(connection.prepareStatement("DISCARD ALL")).thenReturn(statement);
        when(statement.execute()).thenThrow(new SQLException("syntax error at or near \"DISCARD\""));

        assertThatThrownBy(() -> new PooledSessionReset(new ProxySessionProperties(null))
                .apply(connection, DbType.POSTGRESQL, 30)).isInstanceOf(SQLException.class);
        verify(statement).close();
    }
}
