package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisFailedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentAnalysisSkippedEvent;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Moves on a deployment request whose analysis event was lost, so no analysis will ever finish. It never
 * calls a model: it publishes the event {@link DeploymentAnalysisListener} would have published, as
 * skipped when there is nothing to analyze with and as failed otherwise, and the review state
 * machine decides as usual.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StrandedDeploymentAnalysisReconciler {

    private static final String REASON = "The analysis was interrupted and did not finish";

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentPipelineRepository pipelineRepository;
    private final ApplicationEventPublisher eventPublisher;

    /** Transactional because the listeners of the published event only run after a commit. */
    @Transactional
    public boolean reconcile(UUID deploymentRequestId) {
        var request = requestRepository.findById(deploymentRequestId).orElse(null);
        if (request == null || request.getStatus() != QueryStatus.PENDING_AI) {
            return false;
        }
        var pipeline = pipelineRepository.findById(request.getPipelineId()).orElse(null);
        if (DeploymentAnalysisListener.hasNoAnalysis(pipeline)) {
            log.info("AI analysis skipped for stranded deployment request {}", deploymentRequestId);
            eventPublisher.publishEvent(new DeploymentAnalysisSkippedEvent(deploymentRequestId, "ai_disabled"));
        } else {
            log.warn("Deployment request {} never got an AI analysis outcome; sending it to human review",
                    deploymentRequestId);
            eventPublisher.publishEvent(new DeploymentAnalysisFailedEvent(deploymentRequestId, REASON));
        }
        return true;
    }
}
