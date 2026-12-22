package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateAccessDeniedException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;

import java.util.Optional;
import java.util.UUID;

/** Who may read and who may change a saved API call template, always judged on the current row. */
final class ApiCallTemplateAccess {

    private ApiCallTemplateAccess() {
    }

    /** Missing, foreign and private-to-someone-else all fail alike, so existence never leaks. */
    static ApiCallTemplateEntity requireVisible(Optional<ApiCallTemplateEntity> template, UUID id,
                                                UUID organizationId, UUID callerUserId) {
        return template
                .filter(t -> t.getOrganizationId().equals(organizationId))
                .filter(t -> t.getVisibility() == ApiCallTemplateVisibility.TEAM
                        || t.getOwnerId().equals(callerUserId))
                .orElseThrow(() -> new ApiCallTemplateNotFoundException(id));
    }

    static ApiCallTemplateEntity requireOwned(Optional<ApiCallTemplateEntity> template, UUID id,
                                              UUID organizationId, UUID callerUserId) {
        var visible = requireVisible(template, id, organizationId, callerUserId);
        if (!visible.getOwnerId().equals(callerUserId)) {
            throw new ApiCallTemplateAccessDeniedException(id);
        }
        return visible;
    }
}
