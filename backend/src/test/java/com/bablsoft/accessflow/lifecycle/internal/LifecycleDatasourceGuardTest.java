package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LifecycleDatasourceGuardTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();

    @Mock
    private DatasourceLookupService datasourceLookupService;
    @InjectMocks
    private LifecycleDatasourceGuard guard;

    private void datasourceOwnedBy(UUID organizationId) {
        var descriptor = mock(DatasourceConnectionDescriptor.class);
        when(descriptor.organizationId()).thenReturn(organizationId);
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.of(descriptor));
    }

    @Test
    void passesADatasourceOfTheSameOrganization() {
        datasourceOwnedBy(ORG);

        assertThatCode(() -> guard.requireInOrganization(DS, ORG)).doesNotThrowAnyException();
    }

    @Test
    void refusesAnotherOrganizationsDatasourceAsNotFound() {
        datasourceOwnedBy(UUID.randomUUID());

        assertThatThrownBy(() -> guard.requireInOrganization(DS, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void refusesADatasourceThatDoesNotExist() {
        when(datasourceLookupService.findById(DS)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.requireInOrganization(DS, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void refusesAMissingIdWithoutALookup() {
        assertThatThrownBy(() -> guard.requireInOrganization(null, ORG))
                .isInstanceOf(DatasourceNotFoundException.class);
        assertThatThrownBy(() -> guard.requireInOrganization(DS, null))
                .isInstanceOf(DatasourceNotFoundException.class);
        verifyNoInteractions(datasourceLookupService);
    }
}
