package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.workflow.api.MyAccessOverview;

import java.util.List;

/** The caller's own access across datasources (#1448). */
record MyAccessOverviewResponse(boolean queryAdmin, List<MyDatasourceAccessResponse> datasources) {

    static MyAccessOverviewResponse from(MyAccessOverview overview) {
        return new MyAccessOverviewResponse(overview.queryAdmin(),
                overview.datasources().stream().map(MyDatasourceAccessResponse::from).toList());
    }
}
