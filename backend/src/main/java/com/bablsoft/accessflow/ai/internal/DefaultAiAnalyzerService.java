package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisDisabledException;
import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.api.AiBudgetExceededException;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.api.AiRateLimitExceededException;
import com.bablsoft.accessflow.ai.api.AiRateLimiterUnavailableException;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.ByteSizeFormat;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DataClassification;
import com.bablsoft.accessflow.core.api.DataClassificationQueryService;
import com.bablsoft.accessflow.core.api.DataClassificationTagView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.MaskingPolicyResolutionService;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.PersistAiModelResultCommand;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ResolvedColumnMask;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.core.api.SupportedLanguage;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisFailedEvent;
import com.bablsoft.accessflow.core.events.AiAnalysisSkippedEvent;
import com.bablsoft.accessflow.core.api.QueryEstimateSnapshot;
import com.bablsoft.accessflow.proxy.api.QueryCostEstimateService;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class DefaultAiAnalyzerService implements AiAnalyzerService {

    private static final Logger log = LoggerFactory.getLogger(DefaultAiAnalyzerService.class);
    private static final String UNKNOWN_MODEL = "unknown";
    private static final String STRANDED_REASON = "The analysis was interrupted and did not finish";
    private static final String OVERDUE_REASON =
            "The scheduled time passed before the request could be decided";

    private final AiAnalyzerStrategy strategy;
    private final AiConfigRepository aiConfigRepository;
    private final AiConfigOrganizationGuard aiConfigGuard;
    private final SystemPromptRenderer promptRenderer;
    private final AiResponseParser responseParser;
    private final DatasourceLookupService datasourceLookupService;
    private final DatasourceAdminService datasourceAdminService;
    private final QueryRequestLookupService queryRequestLookupService;
    private final DatasourceUserPermissionLookupService permissionLookupService;
    private final AiAnalysisPersistenceService aiAnalysisPersistenceService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final LocalizationConfigService localizationConfigService;
    private final DataClassificationQueryService dataClassificationQueryService;
    private final QueryParser queryParser;
    private final ApplicationEventPublisher eventPublisher;
    private final AiRateLimiter aiRateLimiter;
    private final ObservationRegistry observationRegistry;
    private final QueryCostEstimateService queryCostEstimateService;
    private final MeterRegistry meterRegistry;
    private final MaskingPolicyResolutionService maskingPolicyResolutionService;
    private final Clock clock;

    @Override
    public AiAnalysisResult analyzePreview(UUID datasourceId, String sql, UUID userId,
                                           UUID organizationId, boolean isAdmin) {
        var descriptor = datasourceLookupService.findById(datasourceId)
                .orElseThrow(() -> new AiAnalysisException("Datasource not found: " + datasourceId));
        requireAnalysisEnabled(descriptor);
        var aiConfigId = requireBoundAiConfig(descriptor);
        aiConfigGuard.requireOwnedBy(aiConfigId, descriptor.organizationId());
        var schemaView = datasourceAdminService.introspectSchema(datasourceId, organizationId, userId, isAdmin);
        var restrictedColumns = permissionLookupService.findFor(userId, datasourceId)
                .map(p -> p.restrictedColumns())
                .orElse(List.of());
        var classificationTags = loadClassificationTags(datasourceId, organizationId);
        var schemaContext = promptRenderer.describeSchema(schemaView, restrictedColumns,
                classificationAnnotations(classificationTags),
                maskedColumns(organizationId, datasourceId, userId));
        aiRateLimiter.enforce(organizationId);
        // The plan figures a submitted query's analysis gets, so both judge the same blast
        // radius. Best-effort: no estimate, no context.
        var costEstimateContext = queryCostEstimateService
                .estimatePreview(datasourceId, sql, userId, organizationId, isAdmin)
                .map(DefaultAiAnalyzerService::renderCostEstimate)
                .orElse(null);
        var result = strategy.analyze(sql, descriptor.dbType(), schemaContext,
                costEstimateContext, resolveLanguage(organizationId), aiConfigId);
        return ClassificationRiskBooster.boost(result,
                ClassificationRiskBooster.bumpFor(referencedClassifications(sql,
                        descriptor.dbType(), classificationTags)));
    }

    @Override
    public void analyzeSubmittedQuery(UUID queryRequestId) {
        var snapshot = queryRequestLookupService.findById(queryRequestId).orElse(null);
        if (snapshot == null) {
            log.warn("AI analysis skipped: query request {} not found", queryRequestId);
            return;
        }
        var datasourceId = snapshot.datasourceId();
        var descriptor = datasourceLookupService.findById(datasourceId).orElse(null);
        if (descriptor == null) {
            persistFailureAndPublish(queryRequestId, null,
                    "Datasource not found: " + datasourceId);
            return;
        }
        if (!descriptor.aiAnalysisEnabled()) {
            log.info("AI analysis skipped for query {} — datasource {} has ai_analysis_enabled=false",
                    queryRequestId, datasourceId);
            eventPublisher.publishEvent(
                    new AiAnalysisSkippedEvent(queryRequestId, "ai_analysis_enabled=false"));
            return;
        }
        if (descriptor.aiConfigId() == null) {
            log.warn("AI analysis skipped for query {} — datasource {} has no ai_config bound",
                    queryRequestId, datasourceId);
            persistFailureAndPublish(queryRequestId, null,
                    "No AI configuration bound to datasource " + datasourceId);
            return;
        }
        try {
            // Before the schema is read or anything is sent: the strategy resolves a configuration
            // by id alone, and a binding saved before the write-time check may name a foreign one.
            aiConfigGuard.requireOwnedBy(descriptor.aiConfigId(), descriptor.organizationId());
        } catch (AiNotConfiguredException e) {
            log.warn("AI analysis failed for query {}: {}", queryRequestId, e.getMessage());
            persistFailureAndPublish(queryRequestId, descriptor, e.getMessage());
            return;
        }
        var restrictedColumns = permissionLookupService
                .findFor(snapshot.submittedByUserId(), datasourceId)
                .map(p -> p.restrictedColumns())
                .orElse(List.of());
        var classificationTags = loadClassificationTags(datasourceId, snapshot.organizationId());
        String schemaContext = null;
        try {
            var schemaView = datasourceAdminService.introspectSchemaForSystem(datasourceId, snapshot.organizationId());
            schemaContext = promptRenderer.describeSchema(schemaView, restrictedColumns,
                    classificationAnnotations(classificationTags),
                    maskedColumns(snapshot.organizationId(), datasourceId,
                            snapshot.submittedByUserId()));
        } catch (RuntimeException e) {
            log.warn("Schema introspection failed for query {}: {}", queryRequestId, e.getMessage());
        }
        // AF-624: ensure the pre-flight cost estimate exists (idempotent — the proxy listener may
        // already have computed it) and fold it into the prompt so risk scoring sees the actual
        // blast radius. Best-effort: an estimate failure never blocks analysis.
        String costEstimateContext = buildCostEstimateContext(queryRequestId);
        try {
            aiRateLimiter.enforce(snapshot.organizationId());
            var analysis = analyzeWithObservation(snapshot, descriptor, schemaContext,
                    costEstimateContext);
            var result = ClassificationRiskBooster.boost(analysis, ClassificationRiskBooster.bumpFor(
                    referencedClassifications(snapshot.sqlText(), descriptor.dbType(),
                            classificationTags)));
            var issuesJson = responseParser.issuesAsJson(result.issues());
            var optimizationsJson = responseParser.optimizationsAsJson(result.optimizations());
            var command = new PersistAiAnalysisCommand(
                    result.aiProvider(), result.aiModel(), result.riskScore(), result.riskLevel(),
                    result.summary(), issuesJson, optimizationsJson, result.missingIndexesDetected(),
                    result.affectsRowEstimate(), result.promptTokens(), result.completionTokens(),
                    false, null, toModelResultCommands(result.modelResults()));
            var analysisId = aiAnalysisPersistenceService.persist(queryRequestId, command);
            eventPublisher.publishEvent(new AiAnalysisCompletedEvent(queryRequestId, analysisId,
                    result.riskLevel(), result.riskScore()));
        } catch (AiBudgetExceededException e) {
            log.warn("AI analysis blocked for query {}: monthly token budget exhausted ({})",
                    queryRequestId, e.getMessage());
            persistSentinel(queryRequestId, descriptor, "AI budget exhausted", e.getMessage());
        } catch (AiRateLimitExceededException e) {
            log.warn("AI analysis blocked for query {}: rate limit exceeded ({})",
                    queryRequestId, e.getMessage());
            persistSentinel(queryRequestId, descriptor, "AI rate limit exceeded", e.getMessage());
        } catch (AiRateLimiterUnavailableException e) {
            log.warn("AI analysis failed for query {}: rate limiter unavailable ({})", queryRequestId,
                    e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
            persistSentinel(queryRequestId, descriptor, "AI rate limiter unavailable",
                    e.getMessage());
        } catch (AiAnalysisException | AiAnalysisParseException e) {
            log.warn("AI analysis failed for query {}: {}", queryRequestId, e.getMessage());
            persistFailureAndPublish(queryRequestId, descriptor, e.getMessage());
        }
    }

    @Override
    @Transactional
    public boolean recoverStrandedAnalysis(UUID queryRequestId) {
        var snapshot = queryRequestLookupService.findById(queryRequestId).orElse(null);
        if (snapshot == null || snapshot.status() != QueryStatus.PENDING_AI) {
            return false;
        }
        var descriptor = datasourceLookupService.findById(snapshot.datasourceId()).orElse(null);
        if (descriptor != null && !descriptor.aiAnalysisEnabled()) {
            if (snapshot.scheduledFor() != null && snapshot.scheduledFor().isBefore(clock.instant())) {
                // An automatic approval would run it at once, at a time nobody chose.
                log.warn("Stranded query {} missed its scheduled time; sending it to human review",
                        queryRequestId);
                eventPublisher.publishEvent(new AiAnalysisFailedEvent(queryRequestId, OVERDUE_REASON));
                return true;
            }
            log.info("AI analysis skipped for stranded query {} — datasource {} has "
                    + "ai_analysis_enabled=false", queryRequestId, snapshot.datasourceId());
            eventPublisher.publishEvent(
                    new AiAnalysisSkippedEvent(queryRequestId, "ai_analysis_enabled=false"));
            return true;
        }
        log.warn("Query {} never got an AI analysis outcome; sending it to human review",
                queryRequestId);
        if (aiAnalysisLookupService.findByQueryRequestId(queryRequestId).isPresent()) {
            // The analysis was saved and only its event was lost: keep that row for the reviewer.
            eventPublisher.publishEvent(new AiAnalysisFailedEvent(queryRequestId, STRANDED_REASON));
        } else {
            persistFailureAndPublish(queryRequestId, descriptor, STRANDED_REASON);
        }
        return true;
    }

    /**
     * Invokes the AI strategy under the {@code accessflow.ai.analyze} span (AF-454) so the model
     * call latency, provider, and outcome are traced + timed, and records per-provider token usage
     * on the {@code accessflow.ai.tokens} distribution summary. Tag keys stay constant across the
     * success and failure paths so the meter time series do not split.
     */
    private AiAnalysisResult analyzeWithObservation(QueryRequestSnapshot snapshot,
                                                    DatasourceConnectionDescriptor descriptor,
                                                    String schemaContext,
                                                    String costEstimateContext) {
        // Each tag is set exactly once per branch (no re-add) so the meter series carry the right
        // provider/risk on success and consistent keys on failure.
        Observation observation = Observation.start("accessflow.ai.analyze", observationRegistry);
        try (Observation.Scope ignored = observation.openScope()) {
            var analysis = strategy.analyze(snapshot.sqlText(), descriptor.dbType(), schemaContext,
                    costEstimateContext, resolveLanguage(snapshot.organizationId()),
                    descriptor.aiConfigId());
            observation.lowCardinalityKeyValue("provider", providerTag(analysis.aiProvider()))
                    .lowCardinalityKeyValue("risk_level",
                            analysis.riskLevel() != null ? analysis.riskLevel().name() : "none")
                    .lowCardinalityKeyValue("outcome", "success");
            recordTokenUsage(analysis);
            return analysis;
        } catch (RuntimeException ex) {
            observation.lowCardinalityKeyValue("provider", "unknown")
                    .lowCardinalityKeyValue("risk_level", "none")
                    .lowCardinalityKeyValue("outcome", "failure");
            observation.error(ex);
            throw ex;
        } finally {
            observation.stop();
        }
    }

    private void recordTokenUsage(AiAnalysisResult analysis) {
        var provider = providerTag(analysis.aiProvider());
        meterRegistry.summary("accessflow.ai.tokens", "provider", provider, "type", "prompt")
                .record(analysis.promptTokens());
        meterRegistry.summary("accessflow.ai.tokens", "provider", provider, "type", "completion")
                .record(analysis.completionTokens());
    }

    private static String providerTag(AiProviderType provider) {
        return provider != null ? provider.name() : "unknown";
    }

    private List<PersistAiModelResultCommand> toModelResultCommands(
            List<com.bablsoft.accessflow.ai.api.AiModelResult> modelResults) {
        if (modelResults == null) {
            return List.of();
        }
        return modelResults.stream()
                .map(m -> new PersistAiModelResultCommand(
                        m.provider(), m.model(), m.riskScore(), m.riskLevel(), m.weight(),
                        m.promptTokens(), m.completionTokens(), m.latencyMs(), m.failed(),
                        m.errorMessage()))
                .toList();
    }

    private void requireAnalysisEnabled(DatasourceConnectionDescriptor descriptor) {
        if (!descriptor.aiAnalysisEnabled()) {
            throw new AiAnalysisDisabledException("AI analysis is disabled for this datasource");
        }
    }

    private UUID requireBoundAiConfig(DatasourceConnectionDescriptor descriptor) {
        var aiConfigId = descriptor.aiConfigId();
        if (aiConfigId == null) {
            throw new AiNotConfiguredException("No AI configuration bound to this datasource");
        }
        return aiConfigId;
    }

    /**
     * Best-effort AF-624 prompt context: triggers/reads the persisted estimate and renders it as a
     * short plain-text summary. Null (→ the template's "(no cost estimate available)" fallback)
     * when the estimate is absent, unsupported, or failed.
     */
    private String buildCostEstimateContext(UUID queryRequestId) {
        QueryEstimateSnapshot estimate;
        try {
            estimate = queryCostEstimateService.estimateSubmittedQuery(queryRequestId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("Cost estimate unavailable for query {}: {}", queryRequestId, e.getMessage());
            return null;
        }
        return estimate == null ? null : renderCostEstimate(estimate);
    }

    /** Plain-text summary of an estimate for the prompt; null when it carries nothing usable. */
    private static String renderCostEstimate(QueryEstimateSnapshot estimate) {
        if (estimate.failed() || !estimate.supported()) {
            return null;
        }
        var sb = new StringBuilder();
        if (estimate.affectedRowCount() != null) {
            sb.append("Exact affected-row count for this ").append(estimate.queryType())
                    .append(" (governed SELECT COUNT(*)): ")
                    .append(String.format(Locale.ROOT, "%,d", estimate.affectedRowCount()))
                    .append(" rows.");
        }
        if (estimate.estimatedRows() != null) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append("The engine's execution plan estimates ~")
                    .append(String.format(Locale.ROOT, "%,d", estimate.estimatedRows()))
                    .append(" rows");
            if (estimate.scanType() != null) {
                sb.append(" via ").append(estimate.scanType());
            }
            if (estimate.estimatedCost() != null) {
                sb.append(" (cost ").append(estimate.estimatedCost()).append(')');
            }
            sb.append('.');
        } else if (estimate.scanType() != null) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append("Plan root operation: ").append(estimate.scanType()).append('.');
        }
        if (estimate.estimatedBytesScanned() != null) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append("The warehouse estimates this query will scan ")
                    .append(ByteSizeFormat.format(estimate.estimatedBytesScanned()))
                    .append('.');
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private String resolveLanguage(UUID organizationId) {
        if (organizationId == null) {
            return SupportedLanguage.EN.code();
        }
        try {
            return localizationConfigService.getOrDefault(organizationId).aiReviewLanguage();
        } catch (RuntimeException e) {
            log.warn("Failed to resolve AI review language for org {}: {}", organizationId, e.getMessage());
            return SupportedLanguage.EN.code();
        }
    }

    /**
     * Column refs whose values the proxy masks for this requester, so the prompt can say so.
     * Best-effort: a lookup failure marks nothing and the model rates the column as unmasked.
     */
    private List<String> maskedColumns(UUID organizationId, UUID datasourceId, UUID userId) {
        try {
            return maskingPolicyResolutionService
                    .resolveApplicable(organizationId, datasourceId, userId).stream()
                    .map(ResolvedColumnMask::columnRef)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Failed to resolve masking policies for datasource {}: {}", datasourceId,
                    e.getMessage());
            return List.of();
        }
    }

    private List<DataClassificationTagView> loadClassificationTags(UUID datasourceId, UUID organizationId) {
        try {
            return dataClassificationQueryService.findByDatasource(datasourceId, organizationId);
        } catch (RuntimeException e) {
            log.warn("Failed to load classification tags for datasource {}: {}", datasourceId,
                    e.getMessage());
            return List.of();
        }
    }

    /**
     * Builds the prompt-annotation map keyed by lowercase {@code table} (table-level tags) and
     * {@code table.column} (column-level tags), so the schema context can surface classifications
     * next to each object.
     */
    private Map<String, List<DataClassification>> classificationAnnotations(
            List<DataClassificationTagView> tags) {
        var map = new LinkedHashMap<String, List<DataClassification>>();
        for (var tag : tags) {
            var table = lastSegment(tag.tableName());
            var key = tag.columnName() == null
                    ? table
                    : table + "." + tag.columnName().toLowerCase(Locale.ROOT);
            map.computeIfAbsent(key, k -> new ArrayList<>()).add(tag.classification());
        }
        return map;
    }

    /**
     * Resolves the set of classifications carried by tables the query references, read with the
     * datasource's own parser so an engine's query language is understood too. A statement that
     * reaches a table it does not name may read any tagged one, so it carries every classification
     * on the datasource. Parsing failures (unparseable SQL) yield an empty set — the bump is
     * best-effort and never blocks analysis.
     */
    private Set<DataClassification> referencedClassifications(String sql, DbType dbType,
                                                              List<DataClassificationTagView> tags) {
        if (tags.isEmpty()) {
            return Set.of();
        }
        Set<String> referenced;
        try {
            referenced = queryParser.parse(sql, dbType).referencedTables();
        } catch (RuntimeException e) {
            log.debug("Classification risk: could not resolve referenced tables: {}", e.getMessage());
            return Set.of();
        }
        if (referenced == null || referenced.isEmpty()) {
            return Set.of();
        }
        if (SqlParseResult.reachesUnnamedData(referenced)) {
            var all = EnumSet.noneOf(DataClassification.class);
            tags.forEach(tag -> all.add(tag.classification()));
            return all;
        }
        var referencedTables = referenced.stream().map(this::lastSegment).collect(Collectors.toSet());
        var result = EnumSet.noneOf(DataClassification.class);
        for (var tag : tags) {
            if (referencedTables.contains(lastSegment(tag.tableName()))) {
                result.add(tag.classification());
            }
        }
        return result;
    }

    private String lastSegment(String qualifiedName) {
        if (qualifiedName == null) {
            return "";
        }
        var normalized = qualifiedName.toLowerCase(Locale.ROOT);
        var dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    private void persistFailureAndPublish(UUID queryRequestId,
                                          DatasourceConnectionDescriptor descriptor, String reason) {
        persistSentinel(queryRequestId, descriptor, "AI analysis failed: " + reason, reason);
    }

    /**
     * Writes a sentinel {@code CRITICAL} analysis row (risk 100, no tokens) carrying {@code summary}
     * as the reviewer-facing reason, then publishes {@link AiAnalysisFailedEvent}. Used for provider
     * failures ({@code "AI analysis failed: …"}) and for the AF-55 guardrails
     * ({@code "AI budget exhausted"} / {@code "AI rate limit exceeded"} /
     * {@code "AI rate limiter unavailable"}).
     */
    private void persistSentinel(UUID queryRequestId, DatasourceConnectionDescriptor descriptor,
                                 String summary, String reason) {
        var fallback = resolveSentinelConfig(descriptor);
        var command = new PersistAiAnalysisCommand(
                fallback.provider(), fallback.model(), 100, RiskLevel.CRITICAL,
                summary, "[]", "[]", false, null, 0, 0,
                true, reason);
        try {
            aiAnalysisPersistenceService.persist(queryRequestId, command);
        } catch (RuntimeException persistError) {
            log.error("Failed to persist sentinel AI failure row for query {}: {}",
                    queryRequestId, persistError.getMessage(), persistError);
        }
        eventPublisher.publishEvent(new AiAnalysisFailedEvent(queryRequestId, reason));
    }

    /**
     * The provider and model a failure row names. Looked up within the datasource's organization:
     * the row is shown to its reviewers, and must not name what another organization runs.
     */
    private SentinelConfig resolveSentinelConfig(DatasourceConnectionDescriptor descriptor) {
        if (descriptor == null || descriptor.aiConfigId() == null) {
            return new SentinelConfig(AiProviderType.ANTHROPIC, UNKNOWN_MODEL);
        }
        var aiConfigId = descriptor.aiConfigId();
        try {
            return aiConfigRepository.findByIdAndOrganizationId(aiConfigId, descriptor.organizationId())
                    .map(e -> {
                        var model = (e.getModel() == null || e.getModel().isBlank())
                                ? UNKNOWN_MODEL : e.getModel();
                        return new SentinelConfig(e.getProvider(), model);
                    })
                    .orElse(new SentinelConfig(AiProviderType.ANTHROPIC, UNKNOWN_MODEL));
        } catch (RuntimeException e) {
            log.warn("Failed to resolve AI config {} when recording sentinel failure: {}",
                    aiConfigId, e.getMessage());
            return new SentinelConfig(AiProviderType.ANTHROPIC, UNKNOWN_MODEL);
        }
    }

    private record SentinelConfig(AiProviderType provider, String model) {
    }
}
