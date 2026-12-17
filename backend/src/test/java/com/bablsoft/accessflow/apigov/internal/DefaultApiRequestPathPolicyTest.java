package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultApiRequestPathPolicyTest {

    private final ApiConnectorRepository repository = mock(ApiConnectorRepository.class);
    private final DefaultApiRequestPathPolicy policy = new DefaultApiRequestPathPolicy(repository);
    private final UUID connectorId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    private void connectorAt(String baseUrl) {
        var connector = new ApiConnectorEntity();
        connector.setId(connectorId);
        connector.setBaseUrl(baseUrl);
        when(repository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector));
    }

    @Test
    void aRelativePathNeedsNoLookup() {
        assertThatCode(() -> policy.requireAllowed(connectorId, orgId, "/charges")).doesNotThrowAnyException();
        verifyNoInteractions(repository);
    }

    @Test
    void aMissingConnectorIdNeedsNoLookup() {
        assertThatCode(() -> policy.requireAllowed(null, orgId, "https://other.example/x"))
                .doesNotThrowAnyException();
        verifyNoInteractions(repository);
    }

    @Test
    void anAbsolutePathOnTheBaseOriginIsAllowed() {
        connectorAt("https://api.example.com/v1");

        assertThatCode(() -> policy.requireAllowed(connectorId, orgId, "https://api.example.com/v1/x"))
                .doesNotThrowAnyException();
    }

    @Test
    void anAbsolutePathOnAnotherHostIsRefused() {
        connectorAt("https://api.example.com/v1");

        assertThatThrownBy(() -> policy.requireAllowed(connectorId, orgId, "https://other.example/x"))
                .isInstanceOf(ApiRequestPathNotAllowedException.class);
    }

    @Test
    void anUnknownConnectorIsLeftToTheCaller() {
        when(repository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatCode(() -> policy.requireAllowed(connectorId, orgId, "https://other.example/x"))
                .doesNotThrowAnyException();
    }
}
