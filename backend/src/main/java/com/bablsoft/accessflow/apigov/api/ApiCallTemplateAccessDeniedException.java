package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * The caller can see a {@link ApiCallTemplateVisibility#TEAM} template but does not own it, and tried
 * to change or delete it.
 */
public class ApiCallTemplateAccessDeniedException extends ApiGovException {

    private final UUID templateId;

    public ApiCallTemplateAccessDeniedException(UUID templateId) {
        super("Caller is not the owner of API call template: " + templateId);
        this.templateId = templateId;
    }

    public UUID templateId() {
        return templateId;
    }
}
