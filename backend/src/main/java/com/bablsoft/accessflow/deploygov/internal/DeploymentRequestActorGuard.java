package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.EffectiveDeploymentPermission;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/**
 * The one actor rule of the pipeline-facing writes — confirm-execution, outcome and pushed
 * verification samples: the submitter, an effective {@code can_trigger} holder on the pipeline, or
 * a {@code QUERY_ADMIN}.
 */
@Component
@RequiredArgsConstructor
public class DeploymentRequestActorGuard {

    private final EffectiveDeploymentPermissionResolver permissionResolver;

    public void requireActor(DeploymentRequestEntity request, UUID callerId,
                             Set<Permission> callerPermissions) {
        if (request.getSubmittedBy().equals(callerId)
                || (callerPermissions != null && callerPermissions.contains(Permission.QUERY_ADMIN))
                || canTrigger(request.getPipelineId(), callerId)) {
            return;
        }
        throw new DeploymentRequestPermissionException(
                "Caller may not act on this deployment request");
    }

    public boolean canTrigger(UUID pipelineId, UUID callerId) {
        return permissionResolver.resolve(pipelineId, callerId)
                .map(EffectiveDeploymentPermission::canTrigger)
                .orElse(false);
    }
}
