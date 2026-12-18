package com.bablsoft.accessflow.proxy.api;

import com.bablsoft.accessflow.core.api.QueryEstimateSnapshot;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;

import java.util.Optional;
import java.util.UUID;

/**
 * Computes and persists the pre-flight cost / blast-radius estimate for a submitted query (issue
 * AF-624): the engine's non-committing dry-run plan (estimated rows, scan type, cost) plus, for
 * UPDATE/DELETE, a governed affected-row count. Runs asynchronously right after submission and is
 * consumed by reviewers ({@code GET /queries/{id}}), the routing-policy engine
 * ({@code estimated_rows} / {@code scan_type} conditions), and the AI analyzer's prompt context.
 */
public interface QueryCostEstimateService {

    /**
     * Idempotent: returns the existing estimate when one is already persisted for the query,
     * otherwise computes, persists, and publishes {@code QueryEstimateCompletedEvent} (or
     * {@code QueryEstimateFailedEvent} plus a sentinel row on unexpected errors). Never throws —
     * failures, timeouts, and unsupported engines persist a degraded row instead of blocking the
     * caller. Empty only when the query request itself does not exist.
     */
    Optional<QueryEstimateSnapshot> estimateSubmittedQuery(UUID queryRequestId);

    /**
     * The warehouse's pre-flight bytes-scanned estimate for a statement that has no persisted
     * estimate of its own (#941 — a request-group member), dry-run under the same
     * {@code accessflow.proxy.estimate-timeout} as the submission estimate. Nothing is persisted.
     * Empty when the engine reports no bytes figure, the plan is unsupported, or the dry-run fails —
     * never throws.
     */
    Optional<Long> estimateBytesScanned(QueryExecutionRequest request);

    /**
     * The plan figures of {@link #estimateSubmittedQuery} for SQL that has no {@code query_request}
     * (the editor's AI preview, and each query member of a request group), so its analysis sees the
     * blast radius a submitted query's does. Runs {@code QueryDryRunService}'s governed dry-run for
     * {@code userId} — their row security always, their permission and allow-list unless
     * {@code isAdmin} — under {@code accessflow.proxy.estimate-timeout}, and derives rows / scan
     * type / cost with the code the submission estimate uses. Nothing is persisted or published; ids, plan text and the exact
     * affected-row count are {@code null}. Empty when the engine has no plan, the caller may not
     * run the statement, or the dry-run fails — never throws.
     */
    Optional<QueryEstimateSnapshot> estimatePreview(UUID datasourceId, String sql, UUID userId,
                                                    UUID organizationId, boolean isAdmin);
}
