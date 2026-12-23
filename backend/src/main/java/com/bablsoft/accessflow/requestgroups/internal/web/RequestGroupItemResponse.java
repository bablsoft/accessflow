package com.bablsoft.accessflow.requestgroups.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStopReason;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.fasterxml.jackson.annotation.JsonRawValue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

record RequestGroupItemResponse(
        UUID id,
        int sequenceOrder,
        RequestGroupTargetKind targetKind,
        UUID datasourceId,
        String datasourceName,
        String sqlText,
        QueryType queryType,
        boolean transactional,
        UUID apiConnectorId,
        String apiConnectorName,
        String operationId,
        String verb,
        String requestPath,
        Map<String, String> requestHeaders,
        Map<String, String> queryParams,
        ApiBodyType bodyType,
        String requestContentType,
        String requestBody,
        List<ApiFormField> formFields,
        String binaryFilename,
        UUID aiAnalysisId,
        RiskLevel aiRiskLevel,
        Integer aiRiskScore,
        AiAnalysisDetail aiAnalysis,
        RequestGroupItemStatus status,
        Integer responseStatusCode,
        boolean responseTruncated,
        Integer pagesFetched,
        ApiPaginationStopReason paginationStopReason,
        Long rowsAffected,
        String errorMessage,
        Integer durationMs,
        Instant executedAt,
        /** SQL review findings recorded at submission (#864), rendered into the caller's locale. */
        List<SqlReviewFindingDetail> sqlReviewFindings) {

    static RequestGroupItemResponse from(RequestGroupItemView v,
                                         Function<SqlReviewFinding, String> renderFinding) {
        return new RequestGroupItemResponse(v.id(), v.sequenceOrder(), v.targetKind(), v.datasourceId(),
                v.datasourceName(), v.sqlText(), v.queryType(), v.transactional(), v.apiConnectorId(),
                v.apiConnectorName(), v.operationId(), v.verb(), v.requestPath(), v.requestHeaders(),
                v.queryParams(), v.bodyType(), v.requestContentType(), v.requestBody(), v.formFields(),
                v.binaryFilename(), v.aiAnalysisId(),
                v.aiRiskLevel(), v.aiRiskScore(), AiAnalysisDetail.from(v.aiAnalysis()), v.status(),
                v.responseStatusCode(), v.responseTruncated(), v.pagesFetched(),
                v.paginationStopReason(), v.rowsAffected(), v.errorMessage(), v.durationMs(),
                v.executedAt(),
                v.sqlReviewFindings().stream()
                        .map(f -> SqlReviewFindingDetail.from(f, renderFinding)).toList());
    }

    /** Full embedded member analysis — same shape as the query-detail {@code aiAnalysis} (AF-531). */
    record AiAnalysisDetail(
            UUID id,
            RiskLevel riskLevel,
            int riskScore,
            String summary,
            @JsonRawValue String issues,
            @JsonRawValue String optimizations,
            boolean missingIndexesDetected,
            Long affectsRowEstimate,
            AiProviderType aiProvider,
            String aiModel,
            int promptTokens,
            int completionTokens,
            boolean failed,
            String errorMessage) {

        static AiAnalysisDetail from(QueryDetailView.AiAnalysisDetail src) {
            if (src == null) {
                return null;
            }
            return new AiAnalysisDetail(
                    src.id(),
                    src.riskLevel(),
                    src.riskScore(),
                    src.summary(),
                    src.issuesJson() != null ? src.issuesJson() : "[]",
                    src.optimizationsJson() != null ? src.optimizationsJson() : "[]",
                    src.missingIndexesDetected(),
                    src.affectsRowEstimate(),
                    src.aiProvider(),
                    src.aiModel(),
                    src.promptTokens(),
                    src.completionTokens(),
                    src.failed(),
                    src.errorMessage());
        }
    }
}
