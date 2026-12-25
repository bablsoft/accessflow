package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisException;
import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.DeploymentAnalyzer;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Drives async, fail-safe AI risk scoring of a submitted deployment. On success it persists the
 * analysis (keyed to the deployment request, so token budgeting stays unified) and publishes
 * {@link DeploymentAnalysisCompletedEvent}; when the pipeline has AI disabled it publishes
 * {@link DeploymentAnalysisSkippedEvent}; any provider or parse error publishes
 * {@link DeploymentAnalysisFailedEvent} so the deployment escalates to human review and is never
 * blocked.
 *
 * <p>This listener lives in {@code deploygov} rather than in {@code ai} on purpose: governed-surface
 * modules depend on {@code ai.api}, never the reverse, so {@code ai} stays free of any knowledge of
 * deployments.
 */
@Component
class DeploymentAnalysisListener {

    private static final Logger log = LoggerFactory.getLogger(DeploymentAnalysisListener.class);

    /** A CI job can put a whole changelog in {@code metadata}; the prompt takes a bounded slice. */
    static final int MAX_METADATA_CONTEXT_CHARS = 16_000;

    /**
     * The linked database changes (#1033) get their own budget so a long changelog cannot crowd
     * them out, and each statement its own cap so one large migration cannot starve the rest.
     */
    static final int MAX_LINKED_CHANGES_CONTEXT_CHARS = 24_000;
    static final int MAX_LINKED_SQL_CHARS = 8_000;

    static final String TRUNCATION_MARKER = "\n… (truncated)";
    static final String LINKED_CHANGES_UNAVAILABLE = "(linked changes could not be loaded)";

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentPipelineRepository pipelineRepository;
    private final DeploymentEnvironmentRepository environmentRepository;
    private final DeploymentRequestQueryRepository linkedQueryRepository;
    private final QueryRequestLookupService queryRequestLookupService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final DatasourceLookupService datasourceLookupService;
    private final DeploymentAnalyzer deploymentAnalyzer;
    private final AiAnalysisPersistenceService persistenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate linkedChangesTransaction;

    DeploymentAnalysisListener(DeploymentRequestRepository requestRepository,
                               DeploymentPipelineRepository pipelineRepository,
                               DeploymentEnvironmentRepository environmentRepository,
                               DeploymentRequestQueryRepository linkedQueryRepository,
                               QueryRequestLookupService queryRequestLookupService,
                               AiAnalysisLookupService aiAnalysisLookupService,
                               DatasourceLookupService datasourceLookupService,
                               DeploymentAnalyzer deploymentAnalyzer,
                               AiAnalysisPersistenceService persistenceService,
                               ApplicationEventPublisher eventPublisher,
                               ObjectMapper objectMapper,
                               PlatformTransactionManager transactionManager) {
        this.requestRepository = requestRepository;
        this.pipelineRepository = pipelineRepository;
        this.environmentRepository = environmentRepository;
        this.linkedQueryRepository = linkedQueryRepository;
        this.queryRequestLookupService = queryRequestLookupService;
        this.aiAnalysisLookupService = aiAnalysisLookupService;
        this.datasourceLookupService = datasourceLookupService;
        this.deploymentAnalyzer = deploymentAnalyzer;
        this.persistenceService = persistenceService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        // The lookups are @Transactional and would join the listener's transaction; one that throws
        // marks it rollback-only, and the commit then fails after the AI call was billed. Reading in
        // a separate read-only transaction keeps a failed render from poisoning the listener's.
        this.linkedChangesTransaction = new TransactionTemplate(transactionManager);
        this.linkedChangesTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.linkedChangesTransaction.setReadOnly(true);
    }

    @ApplicationModuleListener
    void onSubmitted(DeploymentSubmittedEvent event) {
        var request = requestRepository.findById(event.deploymentRequestId()).orElse(null);
        if (request == null) {
            return;
        }
        var pipeline = pipelineRepository.findById(request.getPipelineId()).orElse(null);
        if (hasNoAnalysis(pipeline)) {
            log.info("AI analysis skipped for deployment request {} — pipeline {} has no AI analysis",
                    request.getId(), request.getPipelineId());
            eventPublisher.publishEvent(
                    new DeploymentAnalysisSkippedEvent(request.getId(), "ai_disabled"));
            return;
        }
        try {
            var environment = environmentRepository.findById(request.getEnvironmentId()).orElse(null);
            var result = deploymentAnalyzer.analyzeDeployment(
                    new DeploymentAnalyzer.DeploymentAnalysisInput(
                            request.getOrganizationId(), pipeline.getAiConfigId(),
                            pipeline.getProvider().name(), environmentName(environment),
                            request.getVersion(), request.getCommitSha(), request.getArtifactRef(),
                            renderMetadata(request), renderLinkedChanges(request), null));
            var analysisId = persistenceService.persistForDeploymentRequest(request.getId(),
                    toCommand(result));
            request.setAiAnalysisId(analysisId);
            requestRepository.save(request);
            eventPublisher.publishEvent(new DeploymentAnalysisCompletedEvent(request.getId(),
                    analysisId, result.riskLevel(), result.riskScore(), result.summary()));
        } catch (AiAnalysisException | AiAnalysisParseException ex) {
            // AiAnalysisParseException is NOT a subtype of AiAnalysisException — a strict-JSON
            // failure must land here too, never propagate out of the listener.
            log.warn("AI analysis failed for deployment request {}: {}", request.getId(),
                    ex.getMessage());
            eventPublisher.publishEvent(
                    new DeploymentAnalysisFailedEvent(request.getId(), ex.getMessage()));
        }
    }

    /** Whether the pipeline has nothing to analyze with: gone, AI switched off, or no config bound. */
    static boolean hasNoAnalysis(DeploymentPipelineEntity pipeline) {
        return pipeline == null || !pipeline.isAiAnalysisEnabled() || pipeline.getAiConfigId() == null;
    }

    private static String environmentName(DeploymentEnvironmentEntity environment) {
        return environment != null ? environment.getName() : null;
    }

    /** The stored metadata jsonb as prompt context, size-capped. Null when it carries nothing. */
    private String renderMetadata(DeploymentRequestEntity request) {
        var raw = request.getMetadata();
        if (raw == null || raw.isBlank() || "{}".equals(raw.trim())) {
            return null;
        }
        return cap(raw, MAX_METADATA_CONTEXT_CHARS);
    }

    /**
     * The request's linked queries in sequence order, each with its live SQL, type, status,
     * datasource and earlier per-statement AI verdict, size-capped. Null when nothing is linked; a
     * lookup failure degrades to a placeholder line so the analysis still runs.
     */
    private String renderLinkedChanges(DeploymentRequestEntity request) {
        try {
            return linkedChangesTransaction.execute(status -> readLinkedChanges(request.getId()));
        } catch (RuntimeException ex) {
            // Caught outside the inner transaction, which has already rolled back on its own.
            log.warn("Linked changes for deployment request {} could not be loaded: {}",
                    request.getId(), ex.getMessage());
            return LINKED_CHANGES_UNAVAILABLE;
        }
    }

    private String readLinkedChanges(UUID requestId) {
        var links = linkedQueryRepository.findByDeploymentRequestIdOrderBySequenceOrderAsc(requestId);
        if (links.isEmpty()) {
            return null;
        }
        var datasourceNames = new HashMap<UUID, Optional<String>>();
        var out = new StringBuilder();
        for (var link : links) {
            if (!out.isEmpty()) {
                out.append("\n\n");
            }
            appendLink(out, link, datasourceNames);
            if (out.length() > MAX_LINKED_CHANGES_CONTEXT_CHARS) {
                break;
            }
        }
        return cap(out.toString(), MAX_LINKED_CHANGES_CONTEXT_CHARS);
    }

    private void appendLink(StringBuilder out, DeploymentRequestQueryEntity link,
                            Map<UUID, Optional<String>> datasourceNames) {
        out.append('#').append(link.getSequenceOrder());
        QueryRequestSnapshot query = queryRequestLookupService.findById(link.getQueryRequestId())
                .orElse(null);
        if (query == null) {
            out.append(" (query no longer exists)");
            return;
        }
        var datasourceName = query.datasourceId() == null ? Optional.<String>empty()
                : datasourceNames.computeIfAbsent(query.datasourceId(),
                        id -> datasourceLookupService.findRef(id).map(DatasourceRef::name));
        var analysis = aiAnalysisLookupService.findByQueryRequestId(query.id()).orElse(null);
        out.append(" [").append(query.queryType()).append("] status=").append(query.status())
                .append(" datasource=").append(datasourceName.orElse("(unknown)"))
                .append(" prior_ai_risk=").append(priorRisk(analysis));
        if (analysis != null && !analysis.failed() && analysis.summary() != null
                && !analysis.summary().isBlank()) {
            out.append('\n').append(analysis.summary());
        }
        out.append('\n').append(cap(query.sqlText() == null ? "" : query.sqlText(),
                MAX_LINKED_SQL_CHARS));
    }

    private static String priorRisk(AiAnalysisSummaryView analysis) {
        if (analysis == null) {
            return "(none)";
        }
        if (analysis.failed()) {
            return "(analysis failed)";
        }
        return analysis.riskLevel() + "/" + analysis.riskScore();
    }

    private static String cap(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + TRUNCATION_MARKER;
    }

    private PersistAiAnalysisCommand toCommand(AiAnalysisResult result) {
        return new PersistAiAnalysisCommand(result.aiProvider(), result.aiModel(), result.riskScore(),
                result.riskLevel(), result.summary(), objectMapper.writeValueAsString(result.issues()),
                objectMapper.writeValueAsString(result.optimizations()), result.missingIndexesDetected(),
                result.affectsRowEstimate(), result.promptTokens(), result.completionTokens(), false, null);
    }
}
