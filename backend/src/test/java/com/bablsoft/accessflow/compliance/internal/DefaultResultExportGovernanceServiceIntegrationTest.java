package com.bablsoft.accessflow.compliance.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.core.api.DataClassification;
import com.bablsoft.accessflow.core.api.DataClassificationQueryService;
import com.bablsoft.accessflow.core.api.DataClassificationTagView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.ExportPolicyMode;
import com.bablsoft.accessflow.core.api.ExportPolicyResolutionService;
import com.bablsoft.accessflow.core.api.ExportPolicyView;
import com.bablsoft.accessflow.core.api.QueryEngineCatalog;
import com.bablsoft.accessflow.core.api.QueryResultPersistenceService;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.SqlParserService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The export decision over statements read by the real proxy parser: a classified column is
 * found by what the statement references, whatever the result calls it.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultResultExportGovernanceServiceIntegrationTest {

    @Autowired SqlParserService sqlParserService;
    @Autowired QueryEngineCatalog engineCatalog;

    private final ExportPolicyResolutionService policies = mock(ExportPolicyResolutionService.class);
    private final DataClassificationQueryService tags = mock(DataClassificationQueryService.class);

    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final Instant t = Instant.parse("2026-07-01T10:00:00Z");

    private DefaultResultExportGovernanceService service;

    @BeforeEach
    void setUp() {
        service = new DefaultResultExportGovernanceService(policies, tags,
                mock(QuerySnapshotService.class), mock(QueryResultPersistenceService.class),
                mock(AuditLogService.class), mock(ApplicationEventPublisher.class),
                new ObjectMapper(), sqlParserService, engineCatalog);
        when(tags.findByDatasource(datasourceId, orgId)).thenReturn(List.of(
                new DataClassificationTagView(UUID.randomUUID(), datasourceId, "public.customers",
                        "ssn", DataClassification.PII, null, t, t)));
        when(policies.resolveApplicable(orgId, datasourceId, userId)).thenReturn(List.of(
                new ExportPolicyView(UUID.randomUUID(), datasourceId,
                        ExportPolicyMode.DENY_CLASSIFIED, null, List.of(DataClassification.PII),
                        List.of(), List.of(), List.of(), true, t, t)));
    }

    private QuerySnapshotView snapshot(String sql) {
        var tables = sqlParserService.parse(sql, DbType.POSTGRESQL).referencedTables();
        return new QuerySnapshotView(UUID.randomUUID(), UUID.randomUUID(), orgId, datasourceId,
                userId, sql, QueryType.SELECT, false, DbType.POSTGRESQL, List.copyOf(tables),
                "hash", null, null, 1L, 1, t, t, null);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "SELECT ssn AS x FROM customers | x",
            "SELECT upper(c.ssn) FROM public.customers c | upper",
            "SELECT row_to_json(c) FROM customers c | row_to_json",
            "SELECT x FROM (SELECT ssn AS x FROM customers) d | x",
            "SELECT name FROM customers UNION SELECT ssn FROM customers | name",
            "SELECT * FROM customers | id",
            "SELECT id FROM customers WHERE ssn = '1' | id"
    })
    void aStatementThatReferencesTheClassifiedColumnIsDeniedWhateverItReturnsItAs(String sql,
                                                                                 String column) {
        var decision = service.decide(snapshot(sql), List.of(column), userId);

        assertThat(decision.classificationsPresent()).containsExactly(DataClassification.PII);
        assertThat(decision.allowed()).isFalse();
    }

    @Test
    void aStatementThatLeavesTheClassifiedColumnAloneIsAllowed() {
        var decision = service.decide(
                snapshot("SELECT c.id, c.name AS label FROM customers c JOIN orders o ON o.cid = c.id "
                        + "WHERE o.ssn IS NULL"),
                List.of("id", "label"), userId);

        assertThat(decision.classificationsPresent()).isEmpty();
        assertThat(decision.allowed()).isTrue();
    }
}
