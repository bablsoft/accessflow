package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.LinkedQueryExecutionService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** {@code core.api} entry into the query execution path for modules {@code workflow} depends on. */
@Service
@RequiredArgsConstructor
class DefaultLinkedQueryExecutionService implements LinkedQueryExecutionService {

    private final DefaultQueryLifecycleService queryLifecycleService;

    @Override
    public QueryStatus executeLinked(UUID queryRequestId, String trigger) {
        return queryLifecycleService.executeLinked(queryRequestId, trigger);
    }
}
