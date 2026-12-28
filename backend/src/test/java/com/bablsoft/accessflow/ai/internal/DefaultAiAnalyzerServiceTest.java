package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import java.time.Duration;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.api.AiBudgetExceededException;
import com.bablsoft.accessflow.ai.api.AiIssue;
import com.bablsoft.accessflow.ai.api.AiModelResult;
import com.bablsoft.accessflow.ai.api.AiRateLimitExceededException;
import com.bablsoft.accessflow.ai.api.AiRateLimiterUnavailableException;
import com.bablsoft.accessflow.ai.api.OptimizationSuggestion;
import com.bablsoft.accessflow.ai.api.OptimizationType;
import com.bablsoft.accessflow.ai.internal.config.AiRateLimitProperties;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.AiAnalysisStatsLookupService;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DataClassification;
import com.bablsoft.accessflow.core.api.DataClassificationQueryService;
import com.bablsoft.accessflow.core.api.DataClassificationTagView;
import com.bablsoft.accessflow.core.api.DatabaseSchemaView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.LocalizationConfigView;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisFailedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisSkippedEvent;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAiAnalyzerServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    @Mock AiAnalyzerStrategy strategy;
    @Mock AiConfigRepository aiConfigRepository;
    @Mock DatasourceLookupService datasourceLookupService;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock DatasourceUserPermissionLookupService permissionLookupService;
    @Mock AiAnalysisPersistenceService aiAnalysisPersistenceService;
    @Mock com.bablsoft.accessflow.core.api.AiAnalysisLookupService aiAnalysisLookupService;
    @Mock LocalizationConfigService localizationConfigService;
    @Mock DataClassificationQueryService dataClassificationQueryService;
    @Mock QueryParser queryParser;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock AiRateLimiter aiRateLimiter;
    @Mock com.bablsoft.accessflow.proxy.api.QueryCostEstimateService queryCostEstimateService;
    @Mock com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService maskingPolicyResolutionService;

    private final SystemPromptRenderer promptRenderer = new SystemPromptRenderer();
    private final AiResponseParser responseParser = new AiResponseParser(JsonMapper.builder().build());
    private final io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    private final io.micrometer.observation.ObservationRegistry observationRegistry =
            io.micrometer.observation.ObservationRegistry.create();

    private DefaultAiAnalyzerService service;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID queryRequestId = UUID.randomUUID();
    private final UUID aiConfigId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // The real guard over the mocked repository, so the tests exercise the actual check.
        service = new DefaultAiAnalyzerService(strategy, aiConfigRepository,
                new AiConfigOrganizationGuard(aiConfigRepository), promptRenderer, responseParser,
                datasourceLookupService, datasourceAdminService, queryRequestLookupService,
                permissionLookupService, aiAnalysisPersistenceService, aiAnalysisLookupService, localizationConfigService,
                dataClassificationQueryService, queryParser, eventPublisher, aiRateLimiter,
                observationRegistry, queryCostEstimateService, meterRegistry,
                maskingPolicyResolutionService, Clock.fixed(NOW, ZoneOffset.UTC));
        org.mockito.Mockito.lenient().when(localizationConfigService.getOrDefault(any()))
                .thenReturn(new LocalizationConfigView(organizationId, List.of("en"), "en", "en"));
        org.mockito.Mockito.lenient()
                .when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId))
                .thenReturn(true);
        org.mockito.Mockito.lenient()
                .when(aiConfigRepository.findByIdAndOrganizationId(aiConfigId, organizationId))
                .thenReturn(Optional.of(aiConfigEntity("model-x")));
    }

    private AiConfigEntity aiConfigEntity(String model) {
        var entity = new AiConfigEntity();
        entity.setId(aiConfigId);
        entity.setOrganizationId(organizationId);
        entity.setName("Primary");
        entity.setProvider(AiProviderType.ANTHROPIC);
        entity.setModel(model);
        return entity;
    }

    private DatasourceConnectionDescriptor descriptor(DbType dbType) {
        return descriptor(dbType, true, aiConfigId);
    }

    private DatasourceConnectionDescriptor descriptor(DbType dbType, boolean aiEnabled, UUID boundAiConfigId) {
        return new DatasourceConnectionDescriptor(datasourceId, organizationId, dbType, "h",
                5432, "db", "u", "ENC(p)", SslMode.DISABLE, 5, 1000, aiEnabled, boundAiConfigId,
                false, null, null, null, null, null, null, true);
    }

    private DatabaseSchemaView schemaView() {
        return new DatabaseSchemaView(List.of(
                new DatabaseSchemaView.Schema("public", List.of(
                        new DatabaseSchemaView.Table("users", List.of(
                                new DatabaseSchemaView.Column("id", "uuid", false, true)),
                                List.of())))));
    }

    private AiAnalysisResult sampleResult() {
        return new AiAnalysisResult(85, RiskLevel.HIGH, "summary",
                List.of(new AiIssue(RiskLevel.HIGH, "C", "m", "s")),
                false, null, AiProviderType.ANTHROPIC, "model-x", 100, 50,
                List.of(new OptimizationSuggestion(OptimizationType.INDEX,
                        "Add index on users(email)", "Speeds up the lookup",
                        "CREATE INDEX idx_users_email ON users(email)")));
    }

    @Test
    void analyzePreviewResolvesDbTypeAndSchema() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(schemaView());
        when(strategy.analyze(eq("SELECT 1"), eq(DbType.POSTGRESQL), any(), org.mockito.ArgumentMatchers.isNull(), any(),
                eq(aiConfigId))).thenReturn(sampleResult());

        var result = service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false);

        assertThat(result.riskLevel()).isEqualTo(RiskLevel.HIGH);
        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void analyzePreviewThrowsWhenDatasourceMissing() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(AiAnalysisException.class)
                .hasMessageContaining("Datasource not found");
    }

    @Test
    void analyzePreviewThrowsWhenAiAnalysisDisabled() {
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, false, aiConfigId)));

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(com.bablsoft.accessflow.ai.api.AiAnalysisDisabledException.class);
        verify(aiRateLimiter, never()).enforce(any());
    }

    @Test
    void analyzePreviewThrowsWhenAiConfigNotBound() {
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, true, null)));

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(com.bablsoft.accessflow.ai.api.AiNotConfiguredException.class);
        verify(aiRateLimiter, never()).enforce(any());
    }

    @Test
    void analyzePreviewThrowsNotConfiguredWhenTheBoundConfigIsGone() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(com.bablsoft.accessflow.ai.api.AiNotConfiguredException.class);
        verify(aiRateLimiter, never()).enforce(any());
    }

    @Test
    void analyzePreviewRefusesAConfigOfAnotherOrganizationLikeADeletedOne() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);
        when(aiConfigRepository.existsById(aiConfigId)).thenReturn(true);

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(com.bablsoft.accessflow.ai.api.AiNotConfiguredException.class)
                .hasMessage(AiConfigOrganizationGuard.NOT_IN_ORGANIZATION);
        verify(aiRateLimiter, never()).enforce(any());
        verify(datasourceAdminService, never()).introspectSchema(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    // ── a stored binding to another organization's configuration ──────────────

    @Test
    void analyzeSubmittedQueryNeverReachesTheProviderWithAConfigOfAnotherOrganization() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenReturn(false);
        when(aiConfigRepository.existsById(aiConfigId)).thenReturn(true);
        // The foreign row is not visible through the organization-scoped lookup.
        when(aiConfigRepository.findByIdAndOrganizationId(aiConfigId, organizationId))
                .thenReturn(Optional.empty());

        service.analyzeSubmittedQuery(queryRequestId);

        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
        verify(aiRateLimiter, never()).enforce(any());
        // Nothing of the home organization is read for a prompt that is never sent.
        verify(datasourceAdminService, never()).introspectSchemaForSystem(any(), any());
        verify(queryCostEstimateService, never()).estimateSubmittedQuery(any());
        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().failed()).isTrue();
        assertThat(captor.getValue().riskLevel()).isEqualTo(RiskLevel.CRITICAL);
        assertThat(captor.getValue().summary())
                .isEqualTo("AI analysis failed: " + AiConfigOrganizationGuard.NOT_IN_ORGANIZATION);
        // The failure row names no provider or model of the other organization.
        assertThat(captor.getValue().aiModel()).isEqualTo("unknown");
        // Failed, never skipped: a failed analysis goes to human review whatever the plan says.
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(AiAnalysisSkippedEvent.class));
        verify(aiConfigRepository, never()).findById(any());
    }

    @Test
    void analyzeSubmittedQuerySendsNothingWhenTheOwnerOfTheConfigCannotBeChecked() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        var down = new org.springframework.dao.DataAccessResourceFailureException("db unreachable");
        when(aiConfigRepository.existsByIdAndOrganizationId(aiConfigId, organizationId)).thenThrow(down);

        // The failure is not mistaken for "owned"; StrandedQueryAnalysisJob moves the query on later.
        assertThatThrownBy(() -> service.analyzeSubmittedQuery(queryRequestId)).isSameAs(down);
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    @Test
    void theSentinelRowNamesTheProviderAndModelOnlyOfAConfigOfTheDatasourcesOrganization() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenThrow(new AiAnalysisException("provider down"));

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().aiModel()).isEqualTo("model-x");
        verify(aiConfigRepository).findByIdAndOrganizationId(aiConfigId, organizationId);
        verify(aiConfigRepository, never()).findById(any());
    }

    // ── stranded analysis recovery (#580) ─────────────────────────────────────

    @Test
    void recoveryIgnoresAMissingQueryAndOneThatMovedOn() {
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.empty(),
                Optional.of(strandedSnapshot(QueryStatus.PENDING_REVIEW)));

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isFalse();
        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isFalse();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void recoverySkipsTheAnalysisWhenAiIsOff() {
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(strandedSnapshot(QueryStatus.PENDING_AI)));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, false, null)));

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isTrue();

        verify(eventPublisher).publishEvent(any(AiAnalysisSkippedEvent.class));
        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
    }

    /** An automatic approval would run it at once, long after the time its submitter chose. */
    @ParameterizedTest
    @CsvSource({"-1,true", "1,false"})
    void recoverySendsAnOverdueScheduledQueryToReviewEvenWithAiOff(int hoursFromNow, boolean review) {
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId, "SELECT 1",
                        QueryType.SELECT, false, QueryStatus.PENDING_AI, NOW.plus(Duration.ofHours(hoursFromNow)),
                        null, null, false)));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, false, null)));

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isTrue();

        Class<?> expected = review ? AiAnalysisFailedEvent.class : AiAnalysisSkippedEvent.class;
        verify(eventPublisher).publishEvent((Object) any(expected));
        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
    }

    @Test
    void recoveryRecordsAFailedAnalysisWithoutCallingTheModel() {
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(strandedSnapshot(QueryStatus.PENDING_AI)));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isTrue();

        var command = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), command.capture());
        assertThat(command.getValue().failed()).isTrue();
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
        org.mockito.Mockito.verifyNoInteractions(strategy, aiRateLimiter);
    }

    @Test
    void recoveryOfAQueryWhoseDatasourceIsGoneCountsAsFailed() {
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(strandedSnapshot(QueryStatus.PENDING_AI)));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isTrue();
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    /** Only the event was lost, or an earlier recovery already wrote the row: never add a second one. */
    @Test
    void recoveryKeepsAnAnalysisThatWasAlreadySaved() {
        when(queryRequestLookupService.findById(queryRequestId))
                .thenReturn(Optional.of(strandedSnapshot(QueryStatus.PENDING_AI)));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(aiAnalysisLookupService.findByQueryRequestId(queryRequestId)).thenReturn(Optional.of(
                org.mockito.Mockito.mock(com.bablsoft.accessflow.core.api.AiAnalysisSummaryView.class)));

        assertThat(service.recoverStrandedAnalysis(queryRequestId)).isTrue();

        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    private QueryRequestSnapshot strandedSnapshot(QueryStatus status) {
        return new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId, "SELECT 1",
                QueryType.SELECT, false, status, null, null, null, false);
    }

    @Test
    void analyzePreviewIncludesRestrictedColumnMarkerInSchemaContext() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(new com.bablsoft.accessflow.core.api.DatabaseSchemaView(List.of(
                        new com.bablsoft.accessflow.core.api.DatabaseSchemaView.Schema("public", List.of(
                                new com.bablsoft.accessflow.core.api.DatabaseSchemaView.Table("users", List.of(
                                        new com.bablsoft.accessflow.core.api.DatabaseSchemaView.Column(
                                                "ssn", "text", true, false)),
                                        List.of()))))));
        var permission = new com.bablsoft.accessflow.core.api.DatasourceUserPermissionView(
                UUID.randomUUID(), userId, datasourceId, true, false, false, false,
                List.of(), List.of(), List.of("public.users.ssn"), null, List.of(), List.of(), List.of(), null, null);
        when(permissionLookupService.findFor(userId, datasourceId)).thenReturn(Optional.of(permission));
        ArgumentCaptor<String> contextCaptor = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(eq("SELECT ssn FROM users"), eq(DbType.POSTGRESQL), contextCaptor.capture(),
                any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());

        service.analyzePreview(datasourceId, "SELECT ssn FROM users", userId, organizationId, false);

        assertThat(contextCaptor.getValue()).contains("ssn text *RESTRICTED*");
    }

    @Test
    void analyzePreviewPassesThePlanFiguresAsTheCostEstimateContext() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, true))
                .thenReturn(schemaView());
        when(queryCostEstimateService.estimatePreview(datasourceId, "SELECT * FROM users", userId,
                organizationId, true)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(null, null, "postgresql",
                        QueryType.SELECT, true, 4L, null, "Seq Scan", 1.04, null, null, null, null,
                        false, null, 3, null)));
        var costContext = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(eq("SELECT * FROM users"), eq(DbType.POSTGRESQL), any(),
                costContext.capture(), any(), eq(aiConfigId))).thenReturn(sampleResult());

        service.analyzePreview(datasourceId, "SELECT * FROM users", userId, organizationId, true);

        assertThat(costContext.getValue())
                .isEqualTo("The engine's execution plan estimates ~4 rows via Seq Scan (cost 1.04).");
        verify(queryCostEstimateService, never()).estimateSubmittedQuery(any());
    }

    @Test
    void analyzePreviewMarksColumnsMaskedForTheCaller() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(schemaView());
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(new com.bablsoft.accessflow.core.api.ResolvedColumnMask(
                        UUID.randomUUID(), "users.id",
                        com.bablsoft.accessflow.core.api.MaskingStrategy.HASH, java.util.Map.of())));
        var contextCaptor = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(any(), any(), contextCaptor.capture(), any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());

        service.analyzePreview(datasourceId, "SELECT id FROM users", userId, organizationId, false);

        assertThat(contextCaptor.getValue()).contains("id uuid pk not null *MASKED*");
    }

    @Test
    void aMaskingLookupFailureLeavesTheSchemaUnmarked() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(schemaView());
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenThrow(new IllegalStateException("db down"));
        var contextCaptor = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(any(), any(), contextCaptor.capture(), any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());

        service.analyzePreview(datasourceId, "SELECT id FROM users", userId, organizationId, false);

        assertThat(contextCaptor.getValue()).doesNotContain("*MASKED*");
    }

    @Test
    void analyzeSubmittedQueryMarksColumnsMaskedForTheSubmitter() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT id FROM users", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null,
                null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(maskingPolicyResolutionService.resolveApplicable(organizationId, datasourceId, userId))
                .thenReturn(List.of(new com.bablsoft.accessflow.core.api.ResolvedColumnMask(
                        UUID.randomUUID(), "public.users.id",
                        com.bablsoft.accessflow.core.api.MaskingStrategy.FULL, java.util.Map.of())));
        var contextCaptor = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(any(), any(), contextCaptor.capture(), any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        assertThat(contextCaptor.getValue()).contains("id uuid pk not null *MASKED*");
    }

    @Test
    void analyzeSubmittedQueryPersistsResultAndPublishesCompleted() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.MYSQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(strategy.analyze(eq("SELECT 1"), eq(DbType.MYSQL), any(), any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());
        var newAnalysisId = UUID.randomUUID();
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(newAnalysisId);

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        var cmd = cmdCaptor.getValue();
        assertThat(cmd.aiProvider()).isEqualTo(AiProviderType.ANTHROPIC);
        assertThat(cmd.aiModel()).isEqualTo("model-x");
        assertThat(cmd.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(cmd.optimizationsJson()).contains("\"type\":\"INDEX\"")
                .contains("CREATE INDEX idx_users_email ON users(email)");

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue())
                .isInstanceOfSatisfying(AiAnalysisCompletedEvent.class, ev -> {
                    assertThat(ev.queryRequestId()).isEqualTo(queryRequestId);
                    assertThat(ev.aiAnalysisId()).isEqualTo(newAnalysisId);
                });

        // AF-454: the AI call is recorded as the accessflow.ai.tokens distribution summary,
        // split per provider + token type, and the strategy is timed under accessflow.ai.analyze.
        assertThat(meterRegistry.get("accessflow.ai.tokens")
                .tags("provider", "ANTHROPIC", "type", "prompt").summary().totalAmount())
                .isEqualTo(100.0);
        assertThat(meterRegistry.get("accessflow.ai.tokens")
                .tags("provider", "ANTHROPIC", "type", "completion").summary().totalAmount())
                .isEqualTo(50.0);
    }

    @Test
    void theCostEstimateContextCarriesTheWarehouseBytesEstimate() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.MYSQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(queryCostEstimateService.estimateSubmittedQuery(queryRequestId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.core.api.QueryEstimateSnapshot(UUID.randomUUID(),
                        queryRequestId, "bigquery", QueryType.SELECT, true, null, null, null, null,
                        2_500_000_000L, null, null, null, false, null, 5, java.time.Instant.now())));
        var costContext = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(eq("SELECT 1"), eq(DbType.MYSQL), any(), costContext.capture(), any(),
                eq(aiConfigId))).thenReturn(sampleResult());
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        assertThat(costContext.getValue())
                .isEqualTo("The warehouse estimates this query will scan 2.5 GB (2500000000 B).");
    }

    @Test
    void analyzeSubmittedQueryPersistsPerModelBreakdown() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.MYSQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        var multiModel = new AiAnalysisResult(85, RiskLevel.HIGH, "summary",
                List.of(new AiIssue(RiskLevel.HIGH, "C", "m", "s")), false, null,
                AiProviderType.ANTHROPIC, "model-x", 150, 60, List.of(),
                List.of(
                        new AiModelResult(AiProviderType.ANTHROPIC, "model-x", 85, RiskLevel.HIGH, 1.0,
                                100, 40, 900L, false, null),
                        new AiModelResult(AiProviderType.OLLAMA, "llama3", 50, RiskLevel.MEDIUM, 2.0,
                                50, 20, 200L, false, null)));
        when(strategy.analyze(eq("SELECT 1"), eq(DbType.MYSQL), any(), any(), any(), eq(aiConfigId)))
                .thenReturn(multiModel);
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        var cmd = cmdCaptor.getValue();
        assertThat(cmd.modelResults()).hasSize(2);
        assertThat(cmd.modelResults().get(0).model()).isEqualTo("model-x");
        assertThat(cmd.modelResults().get(0).latencyMs()).isEqualTo(900L);
        assertThat(cmd.modelResults().get(1).provider()).isEqualTo(AiProviderType.OLLAMA);
        assertThat(cmd.modelResults().get(1).weight()).isEqualTo(2.0);
    }

    @Test
    void analyzeSubmittedQueryRaisesRiskWhenReferencedTableIsClassified() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT * FROM users", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(dataClassificationQueryService.findByDatasource(datasourceId, organizationId))
                .thenReturn(List.of(new DataClassificationTagView(UUID.randomUUID(), datasourceId, "users",
                        "id", DataClassification.PCI, null, Instant.now(), Instant.now())));
        when(queryParser.parse("SELECT * FROM users", DbType.POSTGRESQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false, List.of("SELECT * FROM users"),
                        Set.of("users")));
        // LLM verdict is MEDIUM/60; PCI adds +30 → 90 → CRITICAL.
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenReturn(new AiAnalysisResult(60, RiskLevel.MEDIUM, "s", List.of(), false, null,
                        AiProviderType.ANTHROPIC, "model-x", 1, 1, List.of()));
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        assertThat(cmdCaptor.getValue().riskScore()).isEqualTo(90);
        assertThat(cmdCaptor.getValue().riskLevel()).isEqualTo(RiskLevel.CRITICAL);

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue())
                .isInstanceOfSatisfying(AiAnalysisCompletedEvent.class,
                        ev -> assertThat(ev.riskScore()).isEqualTo(90));
    }

    /** {@code query_to_xml('select * from cards', …)} names no table; it may read a tagged one. */
    @Test
    void analyzeSubmittedQueryRaisesRiskWhenTheStatementReachesATableItDoesNotName() {
        var sql = "SELECT query_to_xml('select * from cards', true, false, '')";
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                sql, QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(dataClassificationQueryService.findByDatasource(datasourceId, organizationId))
                .thenReturn(List.of(new DataClassificationTagView(UUID.randomUUID(), datasourceId, "cards",
                        null, DataClassification.PCI, null, Instant.now(), Instant.now())));
        when(queryParser.parse(sql, DbType.POSTGRESQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false, List.of(sql), Set.of("*")));
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenReturn(new AiAnalysisResult(60, RiskLevel.MEDIUM, "s", List.of(), false, null,
                        AiProviderType.ANTHROPIC, "model-x", 1, 1, List.of()));
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        assertThat(cmdCaptor.getValue().riskScore()).isEqualTo(90);
    }

    /** The tables are read by the datasource's own parser, so an engine's query counts too. */
    @Test
    void analyzeSubmittedQueryRaisesRiskForAnEngineQueryOnAClassifiedCollection() {
        var query = "db.cards.find({})";
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                query, QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.MONGODB)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(dataClassificationQueryService.findByDatasource(datasourceId, organizationId))
                .thenReturn(List.of(new DataClassificationTagView(UUID.randomUUID(), datasourceId, "cards",
                        null, DataClassification.PCI, null, Instant.now(), Instant.now())));
        when(queryParser.parse(query, DbType.MONGODB))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false, List.of(query), Set.of("cards")));
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenReturn(new AiAnalysisResult(60, RiskLevel.MEDIUM, "s", List.of(), false, null,
                        AiProviderType.ANTHROPIC, "model-x", 1, 1, List.of()));
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        assertThat(cmdCaptor.getValue().riskScore()).isEqualTo(90);
    }

    @Test
    void analyzeSubmittedQueryAnnotatesSchemaContextWithClassifications() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT id FROM users", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(dataClassificationQueryService.findByDatasource(datasourceId, organizationId))
                .thenReturn(List.of(new DataClassificationTagView(UUID.randomUUID(), datasourceId, "users",
                        "id", DataClassification.PII, null, Instant.now(), Instant.now())));
        when(queryParser.parse("SELECT id FROM users", DbType.POSTGRESQL))
                .thenReturn(new SqlParseResult(QueryType.SELECT, false, List.of("SELECT id FROM users"),
                        Set.of("users")));
        ArgumentCaptor<String> contextCaptor = ArgumentCaptor.forClass(String.class);
        when(strategy.analyze(eq("SELECT id FROM users"), eq(DbType.POSTGRESQL), contextCaptor.capture(), any(),
                any(), eq(aiConfigId))).thenReturn(sampleResult());
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        assertThat(contextCaptor.getValue()).contains("id uuid pk not null [PII]");
    }

    @Test
    void analyzeSubmittedQueryPublishesSkippedEventWhenAiAnalysisDisabled() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, false, aiConfigId)));

        service.analyzeSubmittedQuery(queryRequestId);

        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue())
                .isInstanceOfSatisfying(AiAnalysisSkippedEvent.class, ev -> {
                    assertThat(ev.queryRequestId()).isEqualTo(queryRequestId);
                    assertThat(ev.reason()).isEqualTo("ai_analysis_enabled=false");
                });
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelWhenAiConfigNotBound() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId))
                .thenReturn(Optional.of(descriptor(DbType.POSTGRESQL, true, null)));

        service.analyzeSubmittedQuery(queryRequestId);

        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), any());
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelOnStrategyFailure() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenThrow(new AiAnalysisException("provider down"));

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> cmdCaptor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), cmdCaptor.capture());
        var cmd = cmdCaptor.getValue();
        assertThat(cmd.riskLevel()).isEqualTo(RiskLevel.CRITICAL);
        assertThat(cmd.summary()).startsWith("AI analysis failed:");
        assertThat(cmd.aiModel()).isEqualTo("model-x");
        assertThat(cmd.aiProvider()).isEqualTo(AiProviderType.ANTHROPIC);

        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelOnParseFailure() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenThrow(new AiAnalysisParseException("bad json"));

        service.analyzeSubmittedQuery(queryRequestId);

        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    @Test
    void analyzeSubmittedQueryFallsBackToNullSchemaWhenIntrospectionFails() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId))
                .thenThrow(new RuntimeException("connection refused"));
        when(strategy.analyze(eq("SELECT 1"), eq(DbType.POSTGRESQL), eq(null), any(), any(), eq(aiConfigId)))
                .thenReturn(sampleResult());
        when(aiAnalysisPersistenceService.persist(eq(queryRequestId), any())).thenReturn(UUID.randomUUID());

        service.analyzeSubmittedQuery(queryRequestId);

        verify(strategy).analyze(eq("SELECT 1"), eq(DbType.POSTGRESQL), eq(null), any(), any(), eq(aiConfigId));
        verify(eventPublisher).publishEvent(any(AiAnalysisCompletedEvent.class));
    }

    @Test
    void analyzeSubmittedQueryNoOpsWhenSnapshotMissing() {
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.empty());

        service.analyzeSubmittedQuery(queryRequestId);

        verify(aiAnalysisPersistenceService, never()).persist(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelWhenDatasourceMissing() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.empty());

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().summary()).contains("Datasource not found");
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
    }

    @Test
    void sentinelFallsBackToUnknownWhenAiConfigLookupFails() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        when(strategy.analyze(any(), any(), any(), any(), any(), eq(aiConfigId)))
                .thenThrow(new AiAnalysisException("provider down"));
        when(aiConfigRepository.findByIdAndOrganizationId(aiConfigId, organizationId))
                .thenThrow(new RuntimeException("db unreachable"));

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().aiModel()).isEqualTo("unknown");
        assertThat(captor.getValue().aiProvider()).isEqualTo(AiProviderType.ANTHROPIC);
        assertThat(captor.getValue().optimizationsJson()).isEqualTo("[]");
    }

    @Test
    void analyzePreviewPropagatesRateLimitExceeded() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(schemaView());
        org.mockito.Mockito.doThrow(new AiRateLimitExceededException(30, 60))
                .when(aiRateLimiter).enforce(organizationId);

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(AiRateLimitExceededException.class);
        verify(strategy, never()).analyze(any(), any(), any(), any(), any());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelWhenBudgetExhausted() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        org.mockito.Mockito.doThrow(new AiBudgetExceededException(1000, 1000))
                .when(aiRateLimiter).enforce(organizationId);

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        var cmd = captor.getValue();
        assertThat(cmd.summary()).isEqualTo("AI budget exhausted");
        assertThat(cmd.riskLevel()).isEqualTo(RiskLevel.CRITICAL);
        assertThat(cmd.failed()).isTrue();
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
        verify(strategy, never()).analyze(any(), any(), any(), any(), any());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    @Test
    void analyzeSubmittedQueryPersistsSentinelWhenRateLimited() {
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());
        org.mockito.Mockito.doThrow(new AiRateLimitExceededException(30, 60))
                .when(aiRateLimiter).enforce(organizationId);

        service.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().summary()).isEqualTo("AI rate limit exceeded");
        assertThat(captor.getValue().riskLevel()).isEqualTo(RiskLevel.CRITICAL);
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
        verify(strategy, never()).analyze(any(), any(), any(), any(), any());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    /**
     * A Redis outage must not strand a submitted query in {@code PENDING_AI}: the real limiter
     * reports it as {@link AiRateLimiterUnavailableException}, which this path records as a failed
     * analysis so the query moves on to human review instead of the listener throwing.
     */
    @Test
    void analyzeSubmittedQueryRecordsFailedAnalysisWhenLimiterRedisIsDown() {
        var redisTemplate = org.mockito.Mockito.mock(StringRedisTemplate.class);
        when(redisTemplate.opsForValue())
                .thenThrow(new RedisConnectionFailureException("Unable to connect to Redis"));
        var realLimiter = new DefaultAiRateLimiter(redisTemplate, new AiRateLimitProperties(30, 0L),
                org.mockito.Mockito.mock(AiAnalysisStatsLookupService.class),
                Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC));
        var withRealLimiter = new DefaultAiAnalyzerService(strategy, aiConfigRepository,
                new AiConfigOrganizationGuard(aiConfigRepository), promptRenderer,
                responseParser, datasourceLookupService, datasourceAdminService, queryRequestLookupService,
                permissionLookupService, aiAnalysisPersistenceService, aiAnalysisLookupService, localizationConfigService,
                dataClassificationQueryService, queryParser, eventPublisher, realLimiter,
                observationRegistry, queryCostEstimateService, meterRegistry,
                maskingPolicyResolutionService, Clock.fixed(NOW, ZoneOffset.UTC));
        var snapshot = new QueryRequestSnapshot(queryRequestId, datasourceId, organizationId, userId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_AI, null, null, null, false);
        when(queryRequestLookupService.findById(queryRequestId)).thenReturn(Optional.of(snapshot));
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId)).thenReturn(schemaView());

        withRealLimiter.analyzeSubmittedQuery(queryRequestId);

        ArgumentCaptor<PersistAiAnalysisCommand> captor = ArgumentCaptor.forClass(PersistAiAnalysisCommand.class);
        verify(aiAnalysisPersistenceService).persist(eq(queryRequestId), captor.capture());
        assertThat(captor.getValue().summary()).isEqualTo("AI rate limiter unavailable");
        assertThat(captor.getValue().riskLevel()).isEqualTo(RiskLevel.CRITICAL);
        assertThat(captor.getValue().failed()).isTrue();
        verify(eventPublisher).publishEvent(any(AiAnalysisFailedEvent.class));
        verify(strategy, never()).analyze(any(), any(), any(), any(), any());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }

    @Test
    void analyzePreviewPropagatesLimiterUnavailable() {
        when(datasourceLookupService.findById(datasourceId)).thenReturn(Optional.of(descriptor(DbType.POSTGRESQL)));
        when(datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, false))
                .thenReturn(schemaView());
        org.mockito.Mockito.doThrow(new AiRateLimiterUnavailableException(
                        new RedisConnectionFailureException("down")))
                .when(aiRateLimiter).enforce(organizationId);

        assertThatThrownBy(() -> service.analyzePreview(datasourceId, "SELECT 1", userId, organizationId, false))
                .isInstanceOf(AiRateLimiterUnavailableException.class);
        verify(strategy, never()).analyze(any(), any(), any(), any(), any());
        verify(strategy, never()).analyze(any(), any(), any(), any(), any(), any());
    }
}
