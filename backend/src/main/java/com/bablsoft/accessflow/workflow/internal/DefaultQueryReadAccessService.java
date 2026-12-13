package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.workflow.api.QueryReadAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class DefaultQueryReadAccessService implements QueryReadAccessService {

    private final QueryRequestLookupService queryRequestLookupService;

    @Override
    public boolean canRead(UUID queryRequestId, UUID userId, UUID organizationId,
                           Set<Permission> permissions) {
        if (queryRequestId == null || userId == null || organizationId == null) {
            return false;
        }
        return queryRequestLookupService.findById(queryRequestId)
                .filter(snapshot -> organizationId.equals(snapshot.organizationId()))
                .map(snapshot -> isReadableBy(snapshot.submittedByUserId(), userId, permissions))
                .orElse(false);
    }
}
