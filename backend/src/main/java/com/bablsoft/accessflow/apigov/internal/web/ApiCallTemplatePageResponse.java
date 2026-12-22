package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.List;
import java.util.UUID;

public record ApiCallTemplatePageResponse(
        List<ApiCallTemplateResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages) {

    static ApiCallTemplatePageResponse from(PageResponse<ApiCallTemplateView> page, UUID callerUserId) {
        return new ApiCallTemplatePageResponse(
                page.content().stream().map(v -> ApiCallTemplateResponse.from(v, callerUserId)).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }
}
