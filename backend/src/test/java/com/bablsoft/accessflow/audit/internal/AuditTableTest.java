package com.bablsoft.accessflow.audit.internal;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditTableTest {

    private final JdbcTemplate auditJdbcTemplate = mock(JdbcTemplate.class);
    private final AuditTable auditTable = new AuditTable(auditJdbcTemplate);

    @Test
    void namesTheTableWithItsSchemaQuoted() throws SQLException {
        found(row("public", 16400L));

        assertThat(auditTable.qualifiedName()).isEqualTo("\"public\".audit_log");
    }

    @Test
    void doublesAQuoteInTheSchemaName() throws SQLException {
        found(row("odd\"name", 16400L));

        assertThat(auditTable.qualifiedName()).isEqualTo("\"odd\"\"name\".audit_log");
    }

    @Test
    void looksTheNameUpOnce() throws SQLException {
        found(row("public", 16400L));

        auditTable.qualifiedName();
        auditTable.qualifiedName();

        verify(auditJdbcTemplate, times(1)).query(anyString(), any(RowMapper.class));
    }

    @Test
    void recognisesOnlyTheTablesOwnOid() throws SQLException {
        found(row("public", 16400L));

        assertThat(auditTable.is(16400L)).isTrue();
        assertThat(auditTable.is(16401L)).isFalse();
        assertThat(auditTable.is(null)).isFalse();
    }

    @Test
    void asksForTheOidEachTime() throws SQLException {
        found(row("public", 16400L));

        auditTable.is(16400L);
        auditTable.is(16400L);

        verify(auditJdbcTemplate, times(2)).query(anyString(), any(RowMapper.class));
    }

    @Test
    void refusesWhenNoTableIsOwnedByTheAuditRole() throws SQLException {
        found();

        assertThatThrownBy(auditTable::qualifiedName).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("found 0");
        assertThatThrownBy(() -> auditTable.is(16400L)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesWhenTheAuditRoleOwnsTwo() throws SQLException {
        found(row("public", 16400L), row("other", 16500L));

        assertThatThrownBy(auditTable::qualifiedName).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("found 2");
    }

    @Test
    void asksTheCatalogByItsQualifiedNamesForATableTheSessionsRoleOwns() throws SQLException {
        found(row("public", 16400L));

        auditTable.qualifiedName();

        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditJdbcTemplate).query(sql.capture(), any(RowMapper.class));
        assertThat(sql.getValue())
                .contains("pg_catalog.pg_class", "pg_catalog.pg_namespace", "pg_catalog.pg_roles",
                        "c.relkind operator(pg_catalog.=) 'r'", "c.relpersistence operator(pg_catalog.=) 'p'",
                        "r.rolname operator(pg_catalog.=) session_user")
                .doesNotContainPattern("[^(.]= ");
    }

    @Test
    void startUpPassesWhenTheAuditRoleOwnsTheTable() throws SQLException {
        found(row("public", 16400L));

        auditTable.requireAtStartup();

        assertThat(auditTable.qualifiedName()).isEqualTo("\"public\".audit_log");
    }

    @Test
    void startUpFailsWhenTheAuditRoleOwnsNoSuchTable() {
        found();

        assertThatThrownBy(auditTable::requireAtStartup).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUDIT_DB_USER").hasMessageContaining("found 0");
    }

    @Test
    void theStartUpCheckIsBoundToTheReadyEvent() throws NoSuchMethodException {
        var listener = AuditTable.class.getDeclaredMethod("requireAtStartup")
                .getAnnotation(org.springframework.context.event.EventListener.class);

        assertThat(listener.value()).containsExactly(
                org.springframework.boot.context.event.ApplicationReadyEvent.class);
    }

    private static ResultSet row(String schema, long oid) throws SQLException {
        var rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn(schema);
        when(rs.getLong(2)).thenReturn(oid);
        return rs;
    }

    @SuppressWarnings("unchecked")
    private void found(ResultSet... rows) {
        when(auditJdbcTemplate.query(anyString(), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (int i = 0; i < rows.length; i++) {
                mapped.add(mapper.mapRow(rows[i], i));
            }
            return mapped;
        });
    }
}
