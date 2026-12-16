package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.EffectiveDeploymentPermission;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DeploymentRequestActorGuardTest {

    private final UUID submitter = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID pipelineId = UUID.randomUUID();

    private EffectiveDeploymentPermissionResolver permissionResolver;
    private DeploymentRequestActorGuard guard;
    private DeploymentRequestEntity request;

    @BeforeEach
    void setUp() {
        permissionResolver = mock(EffectiveDeploymentPermissionResolver.class);
        guard = new DeploymentRequestActorGuard(permissionResolver);
        request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setPipelineId(pipelineId);
        request.setSubmittedBy(submitter);
    }

    @Test
    void theSubmitterMayAct() {
        assertThatCode(() -> guard.requireActor(request, submitter, Set.of()))
                .doesNotThrowAnyException();
        verifyNoInteractions(permissionResolver);
    }

    @Test
    void anAdminMayAct() {
        assertThatCode(() -> guard.requireActor(request, other, Set.of(Permission.QUERY_ADMIN)))
                .doesNotThrowAnyException();
        verifyNoInteractions(permissionResolver);
    }

    @Test
    void aTriggerHolderMayAct() {
        when(permissionResolver.resolve(pipelineId, other)).thenReturn(Optional.of(grant(true)));

        assertThatCode(() -> guard.requireActor(request, other, null)).doesNotThrowAnyException();
        assertThat(guard.canTrigger(pipelineId, other)).isTrue();
    }

    @Test
    void aGrantWithoutTriggerIsRefused() {
        when(permissionResolver.resolve(pipelineId, other)).thenReturn(Optional.of(grant(false)));

        assertThatThrownBy(() -> guard.requireActor(request, other, Set.of()))
                .isInstanceOf(DeploymentRequestPermissionException.class);
        assertThat(guard.canTrigger(pipelineId, other)).isFalse();
    }

    @Test
    void aCallerWithNoGrantIsRefused() {
        when(permissionResolver.resolve(pipelineId, other)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.requireActor(request, other,
                Set.of(Permission.DEPLOYMENT_REVIEW)))
                .isInstanceOf(DeploymentRequestPermissionException.class);
    }

    private EffectiveDeploymentPermission grant(boolean canTrigger) {
        return new EffectiveDeploymentPermission(pipelineId, other, canTrigger, false, null);
    }
}
