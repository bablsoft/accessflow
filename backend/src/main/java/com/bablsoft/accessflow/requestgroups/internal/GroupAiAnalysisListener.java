package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerService;
import com.bablsoft.accessflow.apigov.api.ApiAssistService;
import com.bablsoft.accessflow.core.api.AiAnalysisPersistenceService;
import com.bablsoft.accessflow.core.api.PersistAiAnalysisCommand;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupItemAnalyzedEvent;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupSubmittedEvent;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Drives async, fail-safe per-member AI risk scoring of a submitted group, then routes the group to
 * review or approval. Query members go through {@link AiAnalyzerService#analyzePreview} and API
 * members through {@link ApiAssistService#analyzeDetailed}; both are persisted to
 * {@code ai_analyses} keyed to the member (AF-531), so the group detail view can embed the full
 * analysis. A member whose analysis fails sends the group to review, whatever its plans say — never
 * blocks it, never lets it auto-approve; a member whose target has AI switched off does not count as
 * failed. The aggregate group risk is the maximum across members; once every member is scored the
 * group resolves its union-of-plans review requirement and transitions to {@code PENDING_REVIEW}
 * (human approval needed) or {@code APPROVED}.
 */
@Component
@RequiredArgsConstructor
class GroupAiAnalysisListener {

    private static final Logger log = LoggerFactory.getLogger(GroupAiAnalysisListener.class);

    private final RequestGroupRepository groupRepository;
    private final RequestGroupItemRepository itemRepository;
    private final AiAnalyzerService aiAnalyzerService;
    private final ApiAssistService apiAssistService;
    private final AiAnalysisPersistenceService aiAnalysisPersistenceService;
    private final GroupAnalysisRouter router;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    @ApplicationModuleListener
    void onSubmitted(RequestGroupSubmittedEvent event) {
        var group = groupRepository.findById(event.requestGroupId()).orElse(null);
        if (group == null || group.getStatus() != RequestGroupStatus.PENDING_AI) {
            return;
        }
        var items = itemRepository.findByGroupIdOrderBySequenceOrderAsc(group.getId());
        RiskLevel maxLevel = null;
        Integer maxScore = null;
        boolean analysisFailed = false;
        for (RequestGroupItemEntity item : items) {
            analysisFailed |= Boolean.FALSE.equals(
                    router.outsideTransaction().execute(status -> analyzeMember(group, item)));
            itemRepository.save(item);
            eventPublisher.publishEvent(new RequestGroupItemAnalyzedEvent(group.getId(), item.getId()));
            if (item.getAiRiskLevel() != null
                    && (maxLevel == null || item.getAiRiskLevel().ordinal() > maxLevel.ordinal())) {
                maxLevel = item.getAiRiskLevel();
            }
            if (item.getAiRiskScore() != null && (maxScore == null || item.getAiRiskScore() > maxScore)) {
                maxScore = item.getAiRiskScore();
            }
        }
        group.setAiRiskLevel(maxLevel);
        group.setAiRiskScore(maxScore);
        groupRepository.save(group);
        router.route(group, items, analysisFailed);
    }

    /**
     * False when the analysis failed. A target with AI switched off has nothing to fail and is
     * skipped before the analyzer runs, which would otherwise spend a rate-limit slot on it.
     */
    private boolean analyzeMember(RequestGroupEntity group, RequestGroupItemEntity item) {
        if (router.isAiSwitchedOff(group, item)) {
            log.info("AI analysis skipped for group {} member {} — AI is off for its target",
                    group.getId(), item.getId());
            return true;
        }
        try {
            if (item.getTargetKind() == RequestGroupTargetKind.QUERY) {
                var result = aiAnalyzerService.analyzePreview(item.getDatasourceId(), item.getSqlText(),
                        group.getSubmittedBy(), group.getOrganizationId(), true);
                var analysisId = aiAnalysisPersistenceService.persistForGroupItem(item.getId(),
                        toCommand(result));
                item.setAiAnalysisId(analysisId);
                item.setAiRiskLevel(result.riskLevel());
                item.setAiRiskScore(result.riskScore());
            } else {
                var result = apiAssistService.analyzeDetailed(item.getApiConnectorId(),
                        group.getOrganizationId(), group.getSubmittedBy(), true,
                        new ApiAssistService.AnalyzeInput(item.getOperationId(), item.getVerb(),
                                item.getRequestPath(), item.getRequestBody(), null));
                var analysisId = aiAnalysisPersistenceService.persistForGroupItem(item.getId(),
                        toCommand(result));
                item.setAiAnalysisId(analysisId);
                item.setAiRiskLevel(result.riskLevel());
                item.setAiRiskScore(result.riskScore());
            }
            return true;
        } catch (RuntimeException ex) {
            // Fail-safe: a failed member analysis escalates (route sends the group to review), never
            // blocks the group.
            log.warn("AI analysis failed for group {} member {}: {}", group.getId(), item.getId(),
                    ex.getMessage());
            return false;
        }
    }

    private PersistAiAnalysisCommand toCommand(AiAnalysisResult result) {
        return new PersistAiAnalysisCommand(result.aiProvider(), result.aiModel(), result.riskScore(),
                result.riskLevel(), result.summary(), objectMapper.writeValueAsString(result.issues()),
                objectMapper.writeValueAsString(result.optimizations()), result.missingIndexesDetected(),
                result.affectsRowEstimate(), result.promptTokens(), result.completionTokens(), false, null);
    }
}
