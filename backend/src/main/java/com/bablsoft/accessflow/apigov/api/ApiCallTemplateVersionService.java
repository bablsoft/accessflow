package com.bablsoft.accessflow.apigov.api;

import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;

import java.util.UUID;

/**
 * Read access to the version history of a saved API call template. Access is decided by the
 * <em>current</em> template, never by a snapshot's own visibility, so a template changed from
 * {@code TEAM} to {@code PRIVATE} does not leak its older versions. Restoring a version changes the
 * template and therefore lives on {@link ApiCallTemplateService#restoreVersion}.
 */
public interface ApiCallTemplateVersionService {

    PageResponse<ApiCallTemplateVersionView> listVersions(UUID templateId, UUID organizationId,
                                                          UUID callerUserId, PageRequest pageRequest);

    ApiCallTemplateVersionView getVersion(UUID templateId, UUID versionId, UUID organizationId,
                                          UUID callerUserId);
}
