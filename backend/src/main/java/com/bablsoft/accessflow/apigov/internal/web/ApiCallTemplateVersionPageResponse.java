package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionView;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.List;

public record ApiCallTemplateVersionPageResponse(
        List<ApiCallTemplateVersionResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages) {

    static ApiCallTemplateVersionPageResponse from(PageResponse<ApiCallTemplateVersionView> page) {
        return new ApiCallTemplateVersionPageResponse(
                page.content().stream().map(ApiCallTemplateVersionResponse::from).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }
}
