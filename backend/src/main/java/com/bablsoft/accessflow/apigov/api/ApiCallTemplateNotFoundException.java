package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * No template with this id is visible to the caller. "Missing" and "not visible" are deliberately not
 * told apart, so another user's private template is never revealed.
 */
public class ApiCallTemplateNotFoundException extends ApiGovException {

    private final UUID templateId;

    public ApiCallTemplateNotFoundException(UUID templateId) {
        super("API call template not found: " + templateId);
        this.templateId = templateId;
    }

    public UUID templateId() {
        return templateId;
    }
}
