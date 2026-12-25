package com.bablsoft.accessflow.ai.api;

import java.util.UUID;

/**
 * Higher-level orchestration entry point for AI analysis. Three paths:
 * <ul>
 *     <li>{@link #analyzePreview} — synchronous, used by the editor preview endpoint. No
 *         persistence; failures propagate as exceptions to the caller.</li>
 *     <li>{@link #analyzeSubmittedQuery} — fired from the {@code QuerySubmittedEvent} listener.
 *         Persists the result (or a sentinel failure row) and emits completion / failure events.
 *         Never throws.</li>
 *     <li>{@link #recoverStrandedAnalysis} — closes an analysis that a crash left without an
 *         outcome. Never calls a model.</li>
 * </ul>
 */
public interface AiAnalyzerService {

    AiAnalysisResult analyzePreview(UUID datasourceId, String sql, UUID userId,
                                    UUID organizationId, boolean isAdmin);

    void analyzeSubmittedQuery(UUID queryRequestId);

    /**
     * Moves a query on whose analysis event was lost (events are not stored, so a crash between
     * submission and the outcome loses it). With AI off for the datasource the analysis counts as
     * skipped and the review plan decides as usual; otherwise it counts as failed and a human
     * decides.
     *
     * @return false when the query is no longer {@code PENDING_AI}
     */
    boolean recoverStrandedAnalysis(UUID queryRequestId);
}
