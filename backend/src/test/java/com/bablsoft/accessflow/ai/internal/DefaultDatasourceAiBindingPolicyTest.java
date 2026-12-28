package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.core.api.IllegalAiConfigBindingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultDatasourceAiBindingPolicyTest {

    @Mock AiConfigOrganizationGuard organizationGuard;
    @InjectMocks DefaultDatasourceAiBindingPolicy policy;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID aiConfigId = UUID.randomUUID();

    @Test
    void aConfigurationOfTheOrganizationIsBindable() {
        when(organizationGuard.isOwnedBy(aiConfigId, organizationId)).thenReturn(true);

        assertThatCode(() -> policy.requireBindable(aiConfigId, organizationId))
                .doesNotThrowAnyException();
    }

    @Test
    void aConfigurationTheOrganizationDoesNotHaveIsRefused() {
        when(organizationGuard.isOwnedBy(aiConfigId, organizationId)).thenReturn(false);

        assertThatThrownBy(() -> policy.requireBindable(aiConfigId, organizationId))
                .isInstanceOfSatisfying(IllegalAiConfigBindingException.class,
                        ex -> assertThat(ex.aiConfigId()).isEqualTo(aiConfigId));
    }
}
