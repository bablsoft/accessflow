package com.bablsoft.accessflow.workflow;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UpdateExecutionResult;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import com.bablsoft.accessflow.workflow.api.QueryLifecycleService;
import com.bablsoft.accessflow.workflow.internal.StrandedQueryExecutionReconciler;
import com.bablsoft.accessflow.workflow.internal.scheduled.RecurringQueryRunJob;
import com.bablsoft.accessflow.workflow.internal.scheduled.ScheduledQueryRunJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1398 end to end: a write that ran on the target but whose outcome could not be saved is never
 * run again by the next job tick. It stays {@code APPROVED} with {@code execution_started_at} set
 * until {@link StrandedQueryExecutionReconciler} records it {@code FAILED} — outcome unknown — and
 * audits it. No customer database is contacted: {@link QueryExecutor} is mocked and every outcome
 * write is made to fail, as during an AccessFlow database outage.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class StrandedQueryExecutionIntegrationTest {

    private static final String SQL = "UPDATE items SET name = 'x' WHERE id = 1";

    @MockitoBean QueryExecutor queryExecutor;
    @MockitoSpyBean QueryRequestStateService queryRequestStateService;

    @Autowired QueryRequestLookupService queryRequestLookupService;
    @Autowired QueryLifecycleService queryLifecycleService;
    @Autowired StrandedQueryExecutionReconciler reconciler;
    @Autowired Clock clock;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        cleanup();
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);
        submitter = saveAdmin();
        datasource = saveDatasource();
        when(queryExecutor.execute(any()))
                .thenReturn(new UpdateExecutionResult(1L, Duration.ofMillis(5)));
        doThrow(new DataAccessResourceFailureException("accessflow db down"))
                .when(queryRequestStateService).recordExecutionOutcome(any());
    }

    @AfterEach
    void cleanup() {
        doCallRealMethod().when(queryRequestStateService).recordExecutionOutcome(any());
        if (organization == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM audit_log WHERE organization_id = ?",
                organization.getId());
        if (datasource != null) {
            jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id = ? "
                    + "AND recurring_parent_id IS NOT NULL", datasource.getId());
            jdbcTemplate.update("DELETE FROM query_requests WHERE datasource_id = ?",
                    datasource.getId());
            datasourceRepository.deleteById(datasource.getId());
        }
        if (submitter != null) {
            userRepository.deleteById(submitter.getId());
        }
        organizationRepository.deleteById(organization.getId());
        organization = null;
        datasource = null;
        submitter = null;
    }

    @Test
    void aScheduledWriteWhoseOutcomeCannotBeSavedIsNeverRunAgain() {
        var queryId = persistScheduledQuery();
        var job = new ScheduledQueryRunJob(queryRequestLookupService, queryLifecycleService);

        job.run();
        job.run();
        job.run();

        verify(queryExecutor, times(1)).execute(any());
        var row = queryRequestRepository.findById(queryId).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(row.getExecutionStartedAt()).isNotNull();
        assertThat(queryRequestLookupService.findStrandedExecutionIds()).containsExactly(queryId);

        assertThatReconcilerFailsAndAudits(queryId);
        job.run();
        verify(queryExecutor, times(1)).execute(any());
    }

    @Test
    void aRecurringOccurrenceWhoseOutcomeCannotBeSavedIsNeverRunAgain() {
        var parentId = persistRecurringParent();
        var job = new RecurringQueryRunJob(queryRequestLookupService, queryLifecycleService, clock);

        job.run();
        job.run();

        verify(queryExecutor, times(1)).execute(any());
        var child = queryRequestRepository.findAll().stream()
                .filter(q -> parentId.equals(q.getRecurringParentId()))
                .findFirst().orElseThrow();
        assertThat(child.getStatus()).isEqualTo(QueryStatus.APPROVED);
        assertThat(child.getExecutionStartedAt()).isNotNull();
        assertThat(queryRequestRepository.findById(parentId).orElseThrow().getExecutionStartedAt())
                .isNull();

        assertThatReconcilerFailsAndAudits(child.getId());
        assertThat(queryRequestRepository.findById(parentId).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.APPROVED);
    }

    private void assertThatReconcilerFailsAndAudits(UUID queryId) {
        doCallRealMethod().when(queryRequestStateService).recordExecutionOutcome(any());

        assertThat(reconciler.reconcile(queryId)).isTrue();

        var row = queryRequestRepository.findById(queryId).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(row.getErrorMessage()).contains("unknown");
        assertThat(queryRequestLookupService.findStrandedExecutionIds()).doesNotContain(queryId);
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM audit_log
                         WHERE resource_id = ? AND action = 'QUERY_FAILED'
                           AND metadata ->> 'trigger' = 'stranded_execution'
                           AND (metadata ->> 'outcome_unknown')::boolean
                        """, Integer.class, queryId)).isEqualTo(1));
    }

    private UUID persistScheduledQuery() {
        var query = baseQuery();
        query.setScheduledFor(Instant.now().minusSeconds(30));
        return queryRequestRepository.save(query).getId();
    }

    private UUID persistRecurringParent() {
        var query = baseQuery();
        query.setRecurrenceRule("PT6H");
        query.setRecurrenceUntil(Instant.now().plus(Duration.ofDays(1)));
        query.setRecurrenceNextRunAt(Instant.now().minusSeconds(5));
        return queryRequestRepository.save(query).getId();
    }

    private QueryRequestEntity baseQuery() {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText(SQL);
        query.setQueryType(QueryType.UPDATE);
        query.setStatus(QueryStatus.APPROVED);
        return query;
    }

    private UserEntity saveAdmin() {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("admin-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("admin");
        user.setPasswordHash("h");
        user.setRole(UserRoleType.ADMIN);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource() {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(organization);
        ds.setName("Customer-" + UUID.randomUUID());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("customer");
        ds.setUsername("u");
        ds.setPasswordEncrypted(encryptionService.encrypt("p"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(3);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }
}
