package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.PersistQueryEstimateCommand;
import com.bablsoft.accessflow.core.api.QueryAffectedRowsResult;
import com.bablsoft.accessflow.core.api.QueryDryRunResult;
import com.bablsoft.accessflow.core.api.QueryEstimateLookupService;
import com.bablsoft.accessflow.core.api.QueryEstimatePersistenceService;
import com.bablsoft.accessflow.core.api.QueryEstimateSnapshot;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryPlanNode;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ResolvedRowSecurityPredicate;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.RowSecurityResolutionService;
import com.bablsoft.accessflow.core.events.QueryEstimateCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryEstimateFailedEvent;
import com.bablsoft.accessflow.proxy.api.QueryExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultQueryCostEstimateServiceTest {

    @Mock QueryEstimateLookupService lookupService;
    @Mock QueryEstimatePersistenceService persistenceService;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock RowSecurityResolutionService rowSecurityResolutionService;
    @Mock QueryExecutor queryExecutor;
    @Mock DefaultQueryDryRunService queryDryRunService;
    @Mock ApplicationEventPublisher eventPublisher;

    private DefaultQueryCostEstimateService service;

    private final UUID queryRequestId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID estimateId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var properties = new ProxyPoolProperties(null, null, null, null, null, null,
                Duration.ofSeconds(5));
        var messageSource = new StaticMessageSource();
        messageSource.setUseCodeAsDefaultMessage(true);
        service = new DefaultQueryCostEstimateService(lookupService, persistenceService,
                queryRequestLookupService, rowSecurityResolutionService, queryExecutor,
                queryDryRunService, properties,
                JsonMapper.builder().build(), eventPublisher, messageSource,
                Clock.fixed(Instant.parse("2026-07-22T10:00:00Z"), ZoneOffset.UTC));
    }

    private QueryRequestSnapshot snapshot(QueryType type, boolean transactional) {
        return new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "DELETE FROM users WHERE active = false", type, transactional,
                QueryStatus.PENDING_AI, null, null, null, false);
    }

    private QueryEstimateSnapshot persistedSnapshot() {
        return new QueryEstimateSnapshot(estimateId, queryRequestId, "postgresql",
                QueryType.DELETE, true, 100L, 90L, "Seq Scan", 12.5, null, null, "raw", null,
                false, null, 3, Instant.now());
    }

    @Test
    void returnsExistingEstimateWithoutRecomputing() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.of(persistedSnapshot()));

        var result = service.estimateSubmittedQuery(queryRequestId);

        assertThat(result).hasValueSatisfying(s -> assertThat(s.id()).isEqualTo(estimateId));
        verifyNoInteractions(queryExecutor, persistenceService, eventPublisher);
    }

    @Test
    void emptyWhenQueryRequestMissing() {
        when(lookupService.findByQueryRequestId(queryRequestId)).thenReturn(Optional.empty());
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.empty());

        assertThat(service.estimateSubmittedQuery(queryRequestId)).isEmpty();
        verifyNoInteractions(queryExecutor, persistenceService);
    }

    @Test
    void transactionalEnvelopePersistsUnsupportedRow() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.DELETE, true)));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        var result = service.estimateSubmittedQuery(queryRequestId);

        assertThat(result).isPresent();
        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().supported()).isFalse();
        assertThat(captor.getValue().unsupportedReason())
                .isEqualTo("error.estimate.transactional_unsupported");
        verify(eventPublisher).publishEvent(any(QueryEstimateCompletedEvent.class));
        verifyNoInteractions(queryExecutor);
    }

    @Test
    void supportedDryRunWithAffectedCountPersistsFullRow() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.DELETE, false)));
        when(rowSecurityResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of());
        var plan = new QueryPlanNode("Seq Scan", "users", 120.0, 44.5, null);
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.DELETE, 120L, plan, "[raw]", Set.of(),
                Duration.ofMillis(12)));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.of("postgresql", 90L, Duration.ofMillis(8)));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        var command = captor.getValue();
        assertThat(command.supported()).isTrue();
        assertThat(command.estimatedRows()).isEqualTo(120L);
        assertThat(command.affectedRowCount()).isEqualTo(90L);
        assertThat(command.scanType()).isEqualTo("Seq Scan");
        assertThat(command.estimatedCost()).isEqualTo(44.5);
        assertThat(command.planJson()).contains("\"operation\":\"Seq Scan\"")
                .contains("\"estimated_rows\":120.0");
        verify(eventPublisher).publishEvent(any(QueryEstimateCompletedEvent.class));
        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRunForDisclosure(requestCaptor.capture());
        assertThat(requestCaptor.getValue().statementTimeoutOverride())
                .isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aWarehouseBytesEstimateIsPersistedWithTheRow() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.SELECT, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "bigquery", QueryType.SELECT, null, null, null, Set.of(), Duration.ofMillis(4))
                .withEstimatedBytesScanned(3_000_000_000L));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().estimatedBytesScanned()).isEqualTo(3_000_000_000L);
    }

    @Test
    void estimateBytesScannedDryRunsUnderTheEstimateTimeoutAndPersistsNothing() {
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, 50,
                null, List.of(), List.of(), List.of(), false, null, List.of());
        when(queryExecutor.dryRun(any())).thenReturn(QueryDryRunResult.of("bigquery",
                QueryType.SELECT, null, null, null, Set.of(), Duration.ofMillis(3))
                .withEstimatedBytesScanned(42L));

        assertThat(service.estimateBytesScanned(request)).contains(42L);

        var captor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRun(captor.capture());
        assertThat(captor.getValue().statementTimeoutOverride()).isEqualTo(Duration.ofSeconds(5));
        assertThat(captor.getValue().maxRowsOverride()).isEqualTo(50);
        verifyNoInteractions(persistenceService, eventPublisher);
    }

    @Test
    void estimateBytesScannedIsEmptyWhenUnsupportedOrFailing() {
        var request = new QueryExecutionRequest(datasourceId, "SELECT 1", QueryType.SELECT, null,
                null, List.of(), List.of(), List.of(), false, null, List.of());
        when(queryExecutor.dryRun(any()))
                .thenReturn(QueryDryRunResult.unsupported("redis"))
                .thenThrow(new IllegalStateException("down"));

        assertThat(service.estimateBytesScanned(request)).isEmpty();
        assertThat(service.estimateBytesScanned(request)).isEmpty();
    }

    @Test
    void writePlanDescendsIntoAccessNodeForScanTypeAndEstimate() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.UPDATE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        // PostgreSQL-style write plan: root ModifyTable with Plan Rows 0, child Seq Scan.
        var scan = new QueryPlanNode("Seq Scan", "users", 2_400_000.0, 44_543.5, null);
        var root = new QueryPlanNode("ModifyTable", "users", 0.0, 44_543.5, null, List.of(scan));
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.UPDATE, 0L, root, "[raw]", Set.of(), Duration.ZERO));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.unsupported("postgresql"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().scanType()).isEqualTo("Seq Scan");
        assertThat(captor.getValue().estimatedRows()).isEqualTo(2_400_000L);
    }

    @Test
    void keepsPredicateDetailAndRawPlanWithoutRowSecurity() {
        var index = new QueryPlanNode("Index Scan", "orders", 1.0, 2.0, "(id = 7)");
        var root = new QueryPlanNode("Nested Loop", null, 10.0, 8.0, "(active = false)",
                List.of(index));
        stubSelectDryRun(List.of(), QueryDryRunResult.of("postgresql", QueryType.SELECT, 10L,
                root, "[raw (active = false)]", Set.of(), Duration.ZERO));

        service.estimateSubmittedQuery(queryRequestId);

        var command = capturePersisted();
        assertThat(command.planJson()).contains("(active = false)").contains("(id = 7)");
        assertThat(command.rawPlan()).isEqualTo("[raw (active = false)]");
    }

    @Test
    void persistsThePlaceholderTextTheDisclosureDryRunReturns() {
        var policyId = UUID.randomUUID();
        var predicates = List.of(new ResolvedRowSecurityPredicate(policyId, "public.users",
                "email", RowSecurityOperator.EQUALS, List.of("dana@acme.example")));
        var index = new QueryPlanNode("Index Scan", "users", 1.0, 2.0, "((email)::text = $1)");
        stubSelectDryRun(predicates, QueryDryRunResult.of("postgresql", QueryType.SELECT, 1L,
                index, null, Set.of(policyId), Duration.ZERO));

        service.estimateSubmittedQuery(queryRequestId);

        var command = capturePersisted();
        assertThat(command.planJson()).contains("((email)::text = $1)")
                .doesNotContain("dana@acme.example");
        assertThat(command.rawPlan()).isNull();
        var requestCaptor = ArgumentCaptor.forClass(QueryExecutionRequest.class);
        verify(queryExecutor).dryRunForDisclosure(requestCaptor.capture());
        assertThat(requestCaptor.getValue().rowSecurityPredicates()).singleElement()
                .satisfies(d -> {
                    assertThat(d.policyId()).isEqualTo(policyId);
                    assertThat(d.values()).containsExactly("dana@acme.example");
                });
        verify(queryExecutor, never()).dryRun(any());
    }

    @Test
    void persistsAStrippedPlanAsReturned() {
        var policyId = UUID.randomUUID();
        var index = new QueryPlanNode("Index Scan", "orders", 1.0, 2.0, null);
        var root = new QueryPlanNode("Nested Loop", null, 10.0, 8.0, null, List.of(index));
        stubSelectDryRun(List.of(), QueryDryRunResult.of("postgresql", QueryType.SELECT, 10L,
                root, null, Set.of(policyId), Duration.ZERO));

        service.estimateSubmittedQuery(queryRequestId);

        var command = capturePersisted();
        assertThat(command.planJson()).contains("\"operation\":\"Nested Loop\"")
                .contains("\"detail\":null");
        assertThat(command.rawPlan()).isNull();
        assertThat(command.scanType()).isEqualTo("Nested Loop");
        assertThat(command.estimatedRows()).isEqualTo(10L);
    }

    @Test
    void previewDerivesThePlanFiguresAndPersistsNothing() {
        var plan = new QueryPlanNode("Seq Scan", "users", 4.0, 1.04, null);
        when(queryDryRunService.dryRun(datasourceId, "SELECT * FROM users", userId, organizationId,
                false, Duration.ofSeconds(5))).thenReturn(QueryDryRunResult.of("postgresql", QueryType.SELECT, 4L, plan,
                "[raw]", Set.of(), Duration.ofMillis(3)).withEstimatedBytesScanned(77L));

        var result = service.estimatePreview(datasourceId, "SELECT * FROM users", userId,
                organizationId, false);

        assertThat(result).hasValueSatisfying(s -> {
            assertThat(s.id()).isNull();
            assertThat(s.queryRequestId()).isNull();
            assertThat(s.supported()).isTrue();
            assertThat(s.failed()).isFalse();
            assertThat(s.queryType()).isEqualTo(QueryType.SELECT);
            assertThat(s.estimatedRows()).isEqualTo(4L);
            assertThat(s.scanType()).isEqualTo("Seq Scan");
            assertThat(s.estimatedCost()).isEqualTo(1.04);
            assertThat(s.estimatedBytesScanned()).isEqualTo(77L);
            assertThat(s.affectedRowCount()).isNull();
            assertThat(s.rawPlan()).isNull();
            assertThat(s.planJson()).isNull();
        });
        verifyNoInteractions(persistenceService, eventPublisher, queryExecutor, lookupService);
    }

    @Test
    void previewOfAWriteReadsTheAccessNodeLikeASubmission() {
        var scan = new QueryPlanNode("Index Scan", "users", 40.0, 8.0, null);
        var modify = new QueryPlanNode("ModifyTable", "users", 0.0, 9.5, null, List.of(scan));
        when(queryDryRunService.dryRun(any(), any(), any(), any(), eq(true), any()))
                .thenReturn(QueryDryRunResult.of("postgresql", QueryType.DELETE, 0L, modify, "[raw]",
                        Set.of(), Duration.ofMillis(3)));

        var result = service.estimatePreview(datasourceId, "DELETE FROM users", userId,
                organizationId, true);

        assertThat(result).hasValueSatisfying(s -> {
            assertThat(s.scanType()).isEqualTo("Index Scan");
            assertThat(s.estimatedRows()).isEqualTo(40L);
            assertThat(s.estimatedCost()).isEqualTo(9.5);
        });
    }

    @Test
    void previewIsEmptyWhenTheEngineHasNoPlanOrTheDryRunIsRefused() {
        when(queryDryRunService.dryRun(any(), any(), any(), any(), eq(false), any()))
                .thenReturn(QueryDryRunResult.unsupported("redis"))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("no"));

        assertThat(service.estimatePreview(datasourceId, "GET k", userId, organizationId, false))
                .isEmpty();
        assertThat(service.estimatePreview(datasourceId, "GET k", userId, organizationId, false))
                .isEmpty();
        verifyNoInteractions(persistenceService, eventPublisher);
    }

    private void stubSelectDryRun(List<ResolvedRowSecurityPredicate> predicates,
                                  QueryDryRunResult dryRun) {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.SELECT, false)));
        when(rowSecurityResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(predicates);
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(dryRun);
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);
    }

    private PersistQueryEstimateCommand capturePersisted() {
        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        return captor.getValue();
    }

    @Test
    void selectSkipsAffectedRowCount() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.SELECT, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.SELECT, 10L, null, null, Set.of(), Duration.ZERO));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        verify(queryExecutor, never()).countAffectedRows(any());
    }

    @Test
    void unsupportedDryRunPersistsLocalizedReason() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.SELECT, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.unsupported("redis"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().supported()).isFalse();
        assertThat(captor.getValue().unsupportedReason()).isEqualTo("error.dry_run.unsupported");
        verify(eventPublisher).publishEvent(any(QueryEstimateCompletedEvent.class));
    }

    @Test
    void unsupportedDryRunKeepsAffectedCountWhenCountWorked() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.UPDATE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.unsupported("custom"));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.of("custom", 7L, Duration.ofMillis(4)));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().supported()).isFalse();
        assertThat(captor.getValue().affectedRowCount()).isEqualTo(7L);
    }

    @Test
    void dryRunFailurePersistsFailedSentinelAndPublishesFailedEvent() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.DELETE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenThrow(new IllegalStateException("boom"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        var result = service.estimateSubmittedQuery(queryRequestId);

        assertThat(result).isPresent();
        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().failed()).isTrue();
        assertThat(captor.getValue().errorMessage()).isEqualTo("boom");
        verify(eventPublisher).publishEvent(any(QueryEstimateFailedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(QueryEstimateCompletedEvent.class));
    }

    @Test
    void countFailureLeavesAffectedRowsNull() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.DELETE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.DELETE, 120L, null, null, Set.of(), Duration.ZERO));
        lenient().when(queryExecutor.countAffectedRows(any()))
                .thenThrow(new IllegalStateException("count failed"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().supported()).isTrue();
        assertThat(captor.getValue().affectedRowCount()).isNull();
        verify(eventPublisher).publishEvent(any(QueryEstimateCompletedEvent.class));
    }

    @Test
    void writePlanSkipsStructuralStepsToTheFirstTableAccessAndStoresAttributes() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.DELETE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        // MySQL-style write plan: query_block -> ordering_operation -> table.
        var table = new QueryPlanNode("range", "users", 40.0, 9.0, null, List.of(),
                java.util.Map.of("key", "idx_created"));
        var ordering = new QueryPlanNode("ordering_operation", null, null, null, null,
                List.of(new QueryPlanNode("nested_loop", null, null, null, null, List.of(table))));
        var root = new QueryPlanNode("query_block", null, null, 12.0, null, List.of(ordering));
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "mysql", QueryType.DELETE, null, root, null, Set.of(), Duration.ZERO));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.unsupported("mysql"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().scanType()).isEqualTo("range");
        assertThat(captor.getValue().estimatedRows()).isEqualTo(40L);
        assertThat(captor.getValue().planJson())
                .contains("\"attributes\":{\"key\":\"idx_created\"}");
    }

    @Test
    void writePlanFallsBackToTheFirstChildWhenNoTableAccessIsBelowIt() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.UPDATE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        var result = new QueryPlanNode("Result", null, 1.0, 0.01, null,
                List.of(new QueryPlanNode("Values", null, 1.0, 0.0, null)));
        var root = new QueryPlanNode("ModifyTable", "users", 0.0, 0.01, null, List.of(result));
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.UPDATE, 0L, root, null, Set.of(), Duration.ZERO));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.unsupported("postgresql"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().scanType()).isEqualTo("Result");
        assertThat(captor.getValue().planJson()).doesNotContain("attributes");
    }

    @Test
    void aPostgresJoinUnderAWriteStaysTheAccessNode() {
        when(lookupService.findByQueryRequestId(queryRequestId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(persistedSnapshot()));
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(snapshot(QueryType.UPDATE, false)));
        when(rowSecurityResolutionService.resolveApplicable(any(), any(), any()))
                .thenReturn(List.of());
        // UPDATE … FROM: the join has no relation of its own but does carry the row figure.
        var join = new QueryPlanNode("Hash Join", null, 3.0, 50.0, null,
                List.of(new QueryPlanNode("Seq Scan", "big", 1_000_000.0, 40.0, null)));
        var root = new QueryPlanNode("ModifyTable", "users", 0.0, 50.0, null, List.of(join));
        when(queryExecutor.dryRunForDisclosure(any())).thenReturn(QueryDryRunResult.of(
                "postgresql", QueryType.UPDATE, 0L, root, null, Set.of(), Duration.ZERO));
        when(queryExecutor.countAffectedRows(any()))
                .thenReturn(QueryAffectedRowsResult.unsupported("postgresql"));
        when(persistenceService.persist(eq(queryRequestId), any())).thenReturn(estimateId);

        service.estimateSubmittedQuery(queryRequestId);

        var captor = ArgumentCaptor.forClass(PersistQueryEstimateCommand.class);
        verify(persistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().scanType()).isEqualTo("Hash Join");
        assertThat(captor.getValue().estimatedRows()).isEqualTo(3L);
    }
}
