package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * A retention policy or an erasure request names its datasource by id, and that id comes from the
 * caller. Its masks, soft-delete rewrite and deletes are then applied to that datasource, so it
 * must be one of the caller's own organization: checked when the policy or request is written, and
 * again before anything is deleted, for a row written before the check existed.
 */
@Component
@RequiredArgsConstructor
class LifecycleDatasourceGuard {

    private final DatasourceLookupService datasourceLookupService;

    /**
     * @throws DatasourceNotFoundException when the datasource does not exist or belongs to another
     *     organization — the same answer for both, so an id cannot be probed
     */
    void requireInOrganization(UUID datasourceId, UUID organizationId) {
        var owned = datasourceId != null && organizationId != null
                && datasourceLookupService.findById(datasourceId)
                        .filter(datasource -> organizationId.equals(datasource.organizationId()))
                        .isPresent();
        if (!owned) {
            throw new DatasourceNotFoundException(datasourceId);
        }
    }
}
