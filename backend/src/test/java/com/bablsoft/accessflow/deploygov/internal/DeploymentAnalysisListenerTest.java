package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiRateLimiterUnavailableException;
import com.bablsoft.accessflow.ai.api.DeploymentAnalyzer;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisCompletedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisFailedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisSkippedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentSubmittedEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestQueryRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeploymentAnalysisListenerTest {

    private static final UUID ORG = UUID.randomUUID();

    private DeploymentRequestRepository requestRepository;
    private DeploymentPipelineRepository pipelineRepository;
    private DeploymentEnvironmentRepository environmentRepository;
    private DeploymentRequestQueryRepository linkedQueryRepository;
    private QueryRequestLookupService queryRequestLookupService;
    private AiAnalysisLookupService aiAnalysisLookupService;
    private DatasourceLookupService datasourceLookupService;
    private DeploymentAnalyzer deploymentAnalyzer;
    private AiAnalysisPersistenceService persistenceService;
    private ApplicationEventPublisher eventPublisher;
    private PlatformTransactionManager transactionManager;
    private TransactionStatus innerTransaction;
    private DeploymentAnalysisListener listener;

    private DeploymentPipelineEntity pipeline;
    private DeploymentEnvironmentEntity environment;

    @BeforeEach
    void setUp() {
        requestRepository = mock(DeploymentRequestRepository.class);
        pipelineRepository = mock(DeploymentPipelineRepository.class);
        environmentRepository = mock(DeploymentEnvironmentRepository.class);
        linkedQueryRepository = mock(DeploymentRequestQueryRepository.class);
        queryRequestLookupService = mock(QueryRequestLookupService.class);
        aiAnalysisLookupService = mock(AiAnalysisLookupService.class);
        datasourceLookupService = mock(DatasourceLookupService.class);
        deploymentAnalyzer = mock(DeploymentAnalyzer.class);
        persistenceService = mock(AiAnalysisPersistenceService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        transactionManager = mock(PlatformTransactionManager.class);
        innerTransaction = mock(TransactionStatus.class);
        lenient().when(transactionManager.getTransaction(any())).thenReturn(innerTransaction);
        listener = new DeploymentAnalysisListener(requestRepository, pipelineRepository,
                environmentRepository, linkedQueryRepository, queryRequestLookupService,
                aiAnalysisLookupService, datasourceLookupService, deploymentAnalyzer,
                persistenceService, eventPublisher, JsonMapper.builder().build(),
                transactionManager);

        pipeline = pipeline(true, UUID.randomUUID());
        environment = environment();
        lenient().when(pipelineRepository.findById(pipeline.getId())).thenReturn(Optional.of(pipeline));
        lenient().when(environmentRepository.findById(environment.getId()))
                .thenReturn(Optional.of(environment));
    }

    @Test
    void unknownRequestIsIgnored() {
        var id = UUID.randomUUID();
        when(requestRepository.findById(id)).thenReturn(Optional.empty());

        listener.onSubmitted(new DeploymentSubmittedEvent(id));

        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void aiDisabledPublishesSkipped() {
        pipeline.setAiAnalysisEnabled(false);
        var request = stubRequest("{}");

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        verify(eventPublisher).publishEvent(any(DeploymentAnalysisSkippedEvent.class));
        verify(deploymentAnalyzer, never()).analyzeDeployment(any());
        verify(linkedQueryRepository, never()).findByDeploymentRequestIdOrderBySequenceOrderAsc(any());
        verify(transactionManager, never()).getTransaction(any());
    }

    @Test
    void missingAiConfigPublishesSkipped() {
        pipeline.setAiConfigId(null);
        var request = stubRequest("{}");

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        verify(eventPublisher).publishEvent(any(DeploymentAnalysisSkippedEvent.class));
    }

    @Test
    void missingPipelinePublishesSkipped() {
        var request = stubRequest("{}");
        when(pipelineRepository.findById(pipeline.getId())).thenReturn(Optional.empty());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        verify(eventPublisher).publishEvent(any(DeploymentAnalysisSkippedEvent.class));
    }

    @Test
    void successPersistsTheAnalysisAndStampsTheRequest() {
        var request = stubRequest("{\"changelog\":\"fix things\"}");
        var analysisId = UUID.randomUUID();
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());
        when(persistenceService.persistForDeploymentRequest(eq(request.getId()), any()))
                .thenReturn(analysisId);

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(request.getAiAnalysisId()).isEqualTo(analysisId);
        verify(requestRepository).save(request);
        var commandCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(persistenceService).persistForDeploymentRequest(eq(request.getId()),
                commandCaptor.capture());
        assertThat(commandCaptor.getValue().failed()).isFalse();
        assertThat(commandCaptor.getValue().issuesJson()).isEqualTo("[]");
        var eventCaptor = ArgumentCaptor.forClass(DeploymentAnalysisCompletedEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(eventCaptor.getValue().aiAnalysisId()).isEqualTo(analysisId);
    }

    @Test
    void theAnalyzerReceivesThePipelineAndEnvironmentContext() {
        var request = stubRequest("{\"changelog\":\"fix things\"}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalyzer.DeploymentAnalysisInput.class);
        verify(deploymentAnalyzer).analyzeDeployment(captor.capture());
        assertThat(captor.getValue().organizationId()).isEqualTo(ORG);
        assertThat(captor.getValue().aiConfigId()).isEqualTo(pipeline.getAiConfigId());
        assertThat(captor.getValue().provider()).isEqualTo("GITHUB_ACTIONS");
        assertThat(captor.getValue().environment()).isEqualTo("production");
        assertThat(captor.getValue().version()).isEqualTo("2.4.1");
        assertThat(captor.getValue().metadataContext()).contains("changelog");
    }

    @Test
    void emptyMetadataBecomesNullContext() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalyzer.DeploymentAnalysisInput.class);
        verify(deploymentAnalyzer).analyzeDeployment(captor.capture());
        assertThat(captor.getValue().metadataContext()).isNull();
    }

    @Test
    void oversizedMetadataIsTruncated() {
        var request = stubRequest("{\"c\":\"" + "x".repeat(40_000) + "\"}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalyzer.DeploymentAnalysisInput.class);
        verify(deploymentAnalyzer).analyzeDeployment(captor.capture());
        assertThat(captor.getValue().metadataContext())
                .hasSizeLessThan(DeploymentAnalysisListener.MAX_METADATA_CONTEXT_CHARS + 100)
                .endsWith("(truncated)");
    }

    @Test
    void providerFailurePublishesFailed() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any()))
                .thenThrow(new AiAnalysisException("provider down"));

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalysisFailedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().reason()).isEqualTo("provider down");
        verify(persistenceService, never()).persistForDeploymentRequest(any(), any());
    }

    @Test
    void strictJsonParseFailurePublishesFailedRatherThanPropagating() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any()))
                .thenThrow(new AiAnalysisParseException("risk_score must be in [0, 100]"));

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalysisFailedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().reason()).contains("risk_score");
    }

    // ── Linked database changes (#1033) ───────────────────────────────────────────────

    @Test
    void noLinksPassesNullLinkedChanges() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext()).isNull();
        verify(queryRequestLookupService, never()).findById(any());
    }

    @Test
    void linksRenderInSequenceOrderWithTheirPriorVerdicts() {
        var request = stubRequest("{}");
        var datasourceId = UUID.randomUUID();
        var first = query(datasourceId, QueryType.DDL, "ALTER TABLE orders ADD COLUMN note text");
        var second = query(datasourceId, QueryType.UPDATE, "UPDATE orders SET note = ''");
        stubLinks(request, first, second);
        when(datasourceLookupService.findRef(datasourceId))
                .thenReturn(Optional.of(new DatasourceRef(datasourceId, "orders-db")));
        when(aiAnalysisLookupService.findByQueryRequestId(first.id()))
                .thenReturn(Optional.of(analysis(first.id(), RiskLevel.HIGH, 72, "adds a column", false)));
        when(aiAnalysisLookupService.findByQueryRequestId(second.id()))
                .thenReturn(Optional.of(analysis(second.id(), RiskLevel.LOW, 10, "backfill", false)));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext()).isEqualTo("""
                #0 [DDL] status=APPROVED datasource=orders-db prior_ai_risk=HIGH/72
                adds a column
                ALTER TABLE orders ADD COLUMN note text

                #1 [UPDATE] status=APPROVED datasource=orders-db prior_ai_risk=LOW/10
                backfill
                UPDATE orders SET note = ''""");
        // One name lookup per distinct datasource.
        verify(datasourceLookupService, times(1)).findRef(datasourceId);
        verify(eventPublisher).publishEvent(any(DeploymentAnalysisCompletedEvent.class));
    }

    @Test
    void missingFailedAndDeletedRenderTheirPlaceholders() {
        var request = stubRequest("{}");
        var noAnalysis = query(UUID.randomUUID(), QueryType.DDL, "CREATE TABLE a (id int)");
        var failed = query(null, QueryType.DELETE, "DELETE FROM a");
        var deletedId = UUID.randomUUID();
        var links = new ArrayList<DeploymentRequestQueryEntity>();
        links.add(link(request, noAnalysis.id(), 0));
        links.add(link(request, failed.id(), 1));
        links.add(link(request, deletedId, 2));
        when(linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(request.getId()))
                .thenReturn(links);
        when(queryRequestLookupService.findById(noAnalysis.id())).thenReturn(Optional.of(noAnalysis));
        when(queryRequestLookupService.findById(failed.id())).thenReturn(Optional.of(failed));
        when(queryRequestLookupService.findById(deletedId)).thenReturn(Optional.empty());
        when(datasourceLookupService.findRef(noAnalysis.datasourceId())).thenReturn(Optional.empty());
        when(aiAnalysisLookupService.findByQueryRequestId(noAnalysis.id())).thenReturn(Optional.empty());
        when(aiAnalysisLookupService.findByQueryRequestId(failed.id()))
                .thenReturn(Optional.of(analysis(failed.id(), null, 0, "boom", true)));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext()).isEqualTo("""
                #0 [DDL] status=APPROVED datasource=(unknown) prior_ai_risk=(none)
                CREATE TABLE a (id int)

                #1 [DELETE] status=APPROVED datasource=(unknown) prior_ai_risk=(analysis failed)
                DELETE FROM a

                #2 (query no longer exists)""");
    }

    @Test
    void aSuccessfulAnalysisWithoutASummaryOmitsTheSummaryLine() {
        var request = stubRequest("{}");
        var nullSummary = query(null, QueryType.DDL, "CREATE INDEX i ON t (c)");
        var blankSummary = query(null, QueryType.DDL, "DROP INDEX i");
        stubLinks(request, nullSummary, blankSummary);
        when(aiAnalysisLookupService.findByQueryRequestId(nullSummary.id()))
                .thenReturn(Optional.of(analysis(nullSummary.id(), RiskLevel.LOW, 5, null, false)));
        when(aiAnalysisLookupService.findByQueryRequestId(blankSummary.id()))
                .thenReturn(Optional.of(analysis(blankSummary.id(), RiskLevel.MEDIUM, 40, "  ", false)));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext()).isEqualTo("""
                #0 [DDL] status=APPROVED datasource=(unknown) prior_ai_risk=LOW/5
                CREATE INDEX i ON t (c)

                #1 [DDL] status=APPROVED datasource=(unknown) prior_ai_risk=MEDIUM/40
                DROP INDEX i""");
    }

    @Test
    void anOversizedStatementIsCappedOnItsOwn() {
        var request = stubRequest("{}");
        var big = query(null, QueryType.DDL,
                "x".repeat(DeploymentAnalysisListener.MAX_LINKED_SQL_CHARS + 500));
        var small = query(null, QueryType.DDL, "DROP INDEX idx_tail");
        stubLinks(request, big, small);
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var context = capturedInput().linkedChangesContext();
        assertThat(context)
                .contains("x".repeat(DeploymentAnalysisListener.MAX_LINKED_SQL_CHARS)
                        + DeploymentAnalysisListener.TRUNCATION_MARKER + "\n\n#1 ")
                .endsWith("DROP INDEX idx_tail");
    }

    @Test
    void theWholeSectionIsCappedWithTheMarker() {
        var request = stubRequest("{}");
        var queries = new ArrayList<QueryRequestSnapshot>();
        for (int i = 0; i < 6; i++) {
            queries.add(query(null, QueryType.DDL,
                    "y".repeat(DeploymentAnalysisListener.MAX_LINKED_SQL_CHARS - 100)));
        }
        stubLinks(request, queries.toArray(QueryRequestSnapshot[]::new));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext())
                .hasSize(DeploymentAnalysisListener.MAX_LINKED_CHANGES_CONTEXT_CHARS
                        + DeploymentAnalysisListener.TRUNCATION_MARKER.length())
                .endsWith(DeploymentAnalysisListener.TRUNCATION_MARKER);
        // Rendering stops once the budget is spent rather than reading every link.
        verify(queryRequestLookupService, never()).findById(queries.get(5).id());
    }

    @Test
    void aLookupFailureDegradesToAPlaceholderAndTheAnalysisStillCompletes() {
        var request = stubRequest("{}");
        var q = query(null, QueryType.DDL, "ALTER TABLE t ADD c int");
        stubLinks(request, q);
        when(queryRequestLookupService.findById(q.id())).thenThrow(new IllegalStateException("db"));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext())
                .isEqualTo(DeploymentAnalysisListener.LINKED_CHANGES_UNAVAILABLE);
        verify(eventPublisher).publishEvent(any(DeploymentAnalysisCompletedEvent.class));
        // The failure is confined to the render's own transaction, never the listener's.
        verify(transactionManager).rollback(innerTransaction);
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void linkedChangesAreReadInTheirOwnReadOnlyTransaction() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertThat(definition.getValue().getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(definition.getValue().isReadOnly()).isTrue();
        verify(transactionManager).commit(innerTransaction);
    }

    @Test
    void aLinkRepositoryFailureDegradesToAPlaceholder() {
        var request = stubRequest("{}");
        when(linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(request.getId()))
                .thenThrow(new IllegalStateException("db"));
        when(deploymentAnalyzer.analyzeDeployment(any())).thenReturn(result());

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        assertThat(capturedInput().linkedChangesContext())
                .isEqualTo(DeploymentAnalysisListener.LINKED_CHANGES_UNAVAILABLE);
        verify(eventPublisher).publishEvent(any(DeploymentAnalysisCompletedEvent.class));
    }

    private DeploymentAnalyzer.DeploymentAnalysisInput capturedInput() {
        var captor = ArgumentCaptor.forClass(DeploymentAnalyzer.DeploymentAnalysisInput.class);
        verify(deploymentAnalyzer).analyzeDeployment(captor.capture());
        return captor.getValue();
    }

    private void stubLinks(DeploymentRequestEntity request, QueryRequestSnapshot... queries) {
        var links = new ArrayList<DeploymentRequestQueryEntity>();
        for (int i = 0; i < queries.length; i++) {
            links.add(link(request, queries[i].id(), i));
            lenient().when(queryRequestLookupService.findById(queries[i].id()))
                    .thenReturn(Optional.of(queries[i]));
        }
        when(linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(request.getId()))
                .thenReturn(links);
    }

    private static DeploymentRequestQueryEntity link(DeploymentRequestEntity request,
                                                     UUID queryRequestId, int sequenceOrder) {
        var entity = new DeploymentRequestQueryEntity();
        entity.setId(UUID.randomUUID());
        entity.setDeploymentRequestId(request.getId());
        entity.setQueryRequestId(queryRequestId);
        entity.setOrganizationId(ORG);
        entity.setSequenceOrder(sequenceOrder);
        return entity;
    }

    private static QueryRequestSnapshot query(UUID datasourceId, QueryType type, String sql) {
        return new QueryRequestSnapshot(UUID.randomUUID(), datasourceId, ORG, UUID.randomUUID(), sql,
                type, false, QueryStatus.APPROVED, null, null, null, false, null, null, null, null);
    }

    private static AiAnalysisSummaryView analysis(UUID queryId, RiskLevel level, int score,
                                                  String summary, boolean failed) {
        return new AiAnalysisSummaryView(UUID.randomUUID(), queryId, level, score, summary, failed,
                failed ? "error" : null);
    }

    private DeploymentRequestEntity stubRequest(String metadata) {
        var request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setOrganizationId(ORG);
        request.setPipelineId(pipeline.getId());
        request.setEnvironmentId(environment.getId());
        request.setVersion("2.4.1");
        request.setCommitSha("abc123");
        request.setMetadata(metadata);
        when(requestRepository.findById(request.getId())).thenReturn(Optional.of(request));
        return request;
    }

    private static AiAnalysisResult result() {
        return new AiAnalysisResult(80, RiskLevel.HIGH, "schema migration", List.of(), false, null,
                AiProviderType.ANTHROPIC, "claude-sonnet-4-20250514", 100, 50, List.of());
    }

    private static DeploymentPipelineEntity pipeline(boolean aiEnabled, UUID aiConfigId) {
        var entity = new DeploymentPipelineEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(ORG);
        entity.setName("payments-api");
        entity.setProvider(PipelineProvider.GITHUB_ACTIONS);
        entity.setAiAnalysisEnabled(aiEnabled);
        entity.setAiConfigId(aiConfigId);
        entity.setActive(true);
        return entity;
    }

    private static DeploymentEnvironmentEntity environment() {
        var entity = new DeploymentEnvironmentEntity();
        entity.setId(UUID.randomUUID());
        entity.setName("production");
        entity.setRequireReview(true);
        return entity;
    }

    /** A Redis outage in the AI limiter must still move the deployment on, never strand it in PENDING_AI. */
    @Test
    void limiterUnavailablePublishesFailed() {
        var request = stubRequest("{}");
        when(deploymentAnalyzer.analyzeDeployment(any())).thenThrow(
                new AiRateLimiterUnavailableException(new RedisConnectionFailureException("down")));

        listener.onSubmitted(new DeploymentSubmittedEvent(request.getId()));

        var captor = ArgumentCaptor.forClass(DeploymentAnalysisFailedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().reason()).isEqualTo("AI rate limiter unavailable");
    }
}
