package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.events.ApiAnalysisFailedEvent;
import com.bablsoft.accessflow.apigov.events.ApiAnalysisSkippedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiRequestRepository;
import com.bablsoft.accessflow.core.api.QueryStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Moves on an API request whose analysis event was lost, so no analysis will ever finish. It never
 * calls a model: it publishes the event {@link ApiAnalysisListener} would have published, as
 * skipped when there is nothing to analyze with and as failed otherwise, and the review state
 * machine decides as usual.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StrandedApiAnalysisReconciler {

    private static final String REASON = "The analysis was interrupted and did not finish";

    private final ApiRequestRepository requestRepository;
    private final ApiConnectorRepository connectorRepository;
    private final ApplicationEventPublisher eventPublisher;

    /** Transactional because the listeners of the published event only run after a commit. */
    @Transactional
    public boolean reconcile(UUID apiRequestId) {
        var request = requestRepository.findById(apiRequestId).orElse(null);
        if (request == null || request.getStatus() != QueryStatus.PENDING_AI) {
            return false;
        }
        var connector = connectorRepository.findById(request.getConnectorId()).orElse(null);
        if (ApiAnalysisListener.hasNoAnalysis(connector)) {
            log.info("AI analysis skipped for stranded API request {}", apiRequestId);
            eventPublisher.publishEvent(new ApiAnalysisSkippedEvent(apiRequestId, "ai_disabled"));
        } else {
            log.warn("API request {} never got an AI analysis outcome; sending it to human review",
                    apiRequestId);
            eventPublisher.publishEvent(new ApiAnalysisFailedEvent(apiRequestId, REASON));
        }
        return true;
    }
}
