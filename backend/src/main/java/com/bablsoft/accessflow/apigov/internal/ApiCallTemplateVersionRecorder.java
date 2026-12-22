package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;

import java.util.UUID;

/**
 * Writes version snapshots and reads version rows for the restore path. Not in {@code apigov.api}
 * because it deals in entities. {@link DefaultApiCallTemplateService} depends on it and never the
 * reverse, which keeps the two services free of a bean cycle.
 */
interface ApiCallTemplateVersionRecorder {

    /**
     * Records the template's current content in the caller's transaction and returns the latest
     * version number. {@code UPDATED} records nothing when the content equals the latest snapshot;
     * {@code CREATED} and {@code RESTORED} always record.
     */
    int recordSnapshot(ApiCallTemplateEntity template, UUID authorId, ApiCallTemplateChangeType changeType);

    /**
     * @throws com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionNotFoundException when the
     *         template has no such version
     */
    ApiCallTemplateVersionEntity requireVersion(UUID templateId, UUID versionId);
}
