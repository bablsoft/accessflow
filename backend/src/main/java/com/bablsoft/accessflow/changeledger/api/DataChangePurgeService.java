package com.bablsoft.accessflow.changeledger.api;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;

import java.util.List;
import java.util.UUID;

/**
 * Removes recorded values before they expire (#1680). The entry of a statement stays until its own
 * expiry, without values and with the time they were removed.
 */
public interface DataChangePurgeService {

    /**
     * What a purge with this filter would remove, per table. Throws the not-found exception of
     * {@code DatasourceAdminService} for a datasource outside the organization.
     *
     * @throws RecordedValuesRangeInvalidException when the filter starts after it ends
     */
    List<RecordedValuesTable> recordedValues(UUID datasourceId, UUID organizationId,
                                             RecordedValuesFilter filter);

    /**
     * Deletes the matching values for good. Values recorded after the call started are never included;
     * nor is a record whose own transaction had not committed by then, so list again afterwards.
     * The {@code DATA_CHANGE_VALUES_PURGED} audit row is written before the delete commits: if it
     * cannot be written, nothing is deleted. A delete that is then rolled back is followed by a
     * {@code DATA_CHANGE_VALUES_PURGE_REVERTED} row. When nothing matches, no row is written.
     *
     * @throws RecordedValuesRangeInvalidException when the filter starts after it ends
     */
    DataChangePurgeResult purge(UUID datasourceId, UUID organizationId, RecordedValuesFilter filter,
                                String reason, UUID actorUserId, RequestAuditContext auditContext);
}
