package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateVersionEntity;

import java.time.Instant;
import java.util.UUID;

/** Fully populated call-template rows for the unit tests in this package. */
final class ApiCallTemplateFixtures {

    static final Instant CREATED = Instant.parse("2026-12-01T10:00:00Z");

    private ApiCallTemplateFixtures() {
    }

    static ApiCallTemplateEntity template(UUID organizationId, UUID ownerId,
                                          ApiCallTemplateVisibility visibility) {
        var e = new ApiCallTemplateEntity();
        e.setId(UUID.randomUUID());
        e.setOrganizationId(organizationId);
        e.setOwnerId(ownerId);
        e.setConnectorId(UUID.randomUUID());
        e.setName("Weekly orders");
        e.setDescription("Open orders");
        e.setTags(new String[] {"finance", "weekly"});
        e.setVisibility(visibility);
        e.setOperationId("listOrders");
        e.setVerb("GET");
        e.setRequestPath("/orders");
        e.setRequestHeaders("{\"Accept\":\"application/json\",\"X-Team\":\"ops\"}");
        e.setQueryParams("{\"status\":\"open\"}");
        e.setBodyType(ApiBodyType.FORM_DATA);
        e.setRequestContentType("multipart/form-data");
        e.setRequestBody("raw");
        e.setFormFields("[{\"key\":\"k\",\"type\":\"TEXT\",\"value\":\"v\"}]");
        e.setBinaryFilename("orders.bin");
        e.setCreatedAt(CREATED);
        e.setUpdatedAt(CREATED);
        return e;
    }

    /** A snapshot with the template's content, its JSON spelled the way PostgreSQL returns jsonb. */
    static ApiCallTemplateVersionEntity version(ApiCallTemplateEntity template, int number) {
        var e = new ApiCallTemplateVersionEntity();
        e.setId(UUID.randomUUID());
        e.setTemplateId(template.getId());
        e.setOrganizationId(template.getOrganizationId());
        e.setVersionNumber(number);
        e.setConnectorId(template.getConnectorId());
        e.setName(template.getName());
        e.setDescription(template.getDescription());
        e.setTags(template.getTags().clone());
        e.setVisibility(template.getVisibility());
        e.setOperationId(template.getOperationId());
        e.setVerb(template.getVerb());
        e.setRequestPath(template.getRequestPath());
        e.setRequestHeaders("{\"X-Team\": \"ops\", \"Accept\": \"application/json\"}");
        e.setQueryParams("{\"status\": \"open\"}");
        e.setBodyType(template.getBodyType());
        e.setRequestContentType(template.getRequestContentType());
        e.setRequestBody(template.getRequestBody());
        e.setFormFields("[{\"key\": \"k\", \"type\": \"TEXT\", \"value\": \"v\"}]");
        e.setBinaryFilename(template.getBinaryFilename());
        e.setChangeType(ApiCallTemplateChangeType.CREATED);
        e.setAuthorId(template.getOwnerId());
        e.setCreatedAt(CREATED);
        return e;
    }
}
