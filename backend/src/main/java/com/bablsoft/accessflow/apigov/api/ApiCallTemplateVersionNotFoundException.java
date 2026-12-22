package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * The template has no version with this id.
 */
public class ApiCallTemplateVersionNotFoundException extends ApiGovException {

    private final UUID templateId;
    private final UUID versionId;

    public ApiCallTemplateVersionNotFoundException(UUID templateId, UUID versionId) {
        super("API call template version not found: " + versionId + " (template " + templateId + ")");
        this.templateId = templateId;
        this.versionId = versionId;
    }

    public UUID templateId() {
        return templateId;
    }

    public UUID versionId() {
        return versionId;
    }
}
