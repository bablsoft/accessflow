package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Decides whether the rows an execution changes are recorded, and opens the recording (#1656). */
@Component
@RequiredArgsConstructor
class DataChangeCaptureFactory {

    private final DataChangeRecorder recorder;
    private final MessageSource messageSource;

    /**
     * Empty for an execution that changes no existing row, for one without an origin
     * (data-lifecycle erasure and retention never carry one) and for a datasource whose ledger is
     * off. A batch is always opened, whatever it starts with: the capture decides per statement.
     */
    Optional<DataChangeCapture> open(QueryExecutionRequest request, DbType dbType,
                                     int timeoutSeconds, long maxBytes) {
        if (request.dataChangeOrigin() == null || !canChangeRows(request)) {
            return Optional.empty();
        }
        return recorder.policyFor(request.datasourceId())
                .map(policy -> new DataChangeCapture(recorder, messageSource, request, dbType,
                        policy, timeoutSeconds, maxBytes));
    }

    private static boolean canChangeRows(QueryExecutionRequest request) {
        return request.transactional() || switch (request.queryType()) {
            case UPDATE, DELETE -> true;
            // An upsert; REPLACE and MERGE are of type OTHER.
            case INSERT, OTHER ->
                    DataChangePlan.of(request.sql()) instanceof DataChangePlan.Unrecordable;
            case SELECT, DDL -> false;
        };
    }
}
