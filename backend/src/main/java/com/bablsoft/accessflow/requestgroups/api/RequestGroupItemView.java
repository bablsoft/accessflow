package com.bablsoft.accessflow.requestgroups.api;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read model for a single group member (query or API call) plus its AI risk and run outcome. */
public record RequestGroupItemView(
        UUID id,
        int sequenceOrder,
        RequestGroupTargetKind targetKind,
        // QUERY
        UUID datasourceId,
        String datasourceName,
        String sqlText,
        QueryType queryType,
        boolean transactional,
        // API_CALL
        UUID apiConnectorId,
        String apiConnectorName,
        String operationId,
        String verb,
        String requestPath,
        // API_CALL composition — populated on the group detail view only so a DRAFT can be
        // re-opened for editing (issue #559); null/empty on list views
        Map<String, String> requestHeaders,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String requestContentType,
        String requestBody,
        List<ApiFormField> formFields,
        String binaryFilename,
        // AI
        UUID aiAnalysisId,
        RiskLevel aiRiskLevel,
        Integer aiRiskScore,
        /** Full embedded analysis — populated on the group detail view only (AF-531). */
        QueryDetailView.AiAnalysisDetail aiAnalysis,
        // Outcome
        RequestGroupItemStatus status,
        Integer responseStatusCode,
        /** API_CALL: the stored response is incomplete. Always false for a QUERY member. */
        boolean responseTruncated,
        /** API_CALL: how many upstream pages were merged; null when it ran as a single call. */
        Integer pagesFetched,
        /** API_CALL: why the page loop stopped; null when it ran as a single call. */
        ApiPaginationStopReason paginationStopReason,
        Long rowsAffected,
        String errorMessage,
        Integer durationMs,
        Instant executedAt,
        /**
         * Deterministic SQL review findings recorded for a QUERY member when the group was submitted
         * (#864) — populated on the group detail view only; empty for API_CALL members and on list
         * views.
         */
        List<SqlReviewFinding> sqlReviewFindings) {

    public RequestGroupItemView {
        sqlReviewFindings = sqlReviewFindings == null ? List.of() : List.copyOf(sqlReviewFindings);
    }
}
