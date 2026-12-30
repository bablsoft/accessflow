package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.OrganizationAdminService;
import com.bablsoft.accessflow.core.api.OrganizationSetupLookupService;
import com.bablsoft.accessflow.core.api.OrganizationView;
import com.bablsoft.accessflow.core.api.UpdateOrganizationCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultGovernanceDomainsServiceTest {

    private static final UUID ORG = UUID.randomUUID();

    private final OrganizationSetupLookupService lookup = mock(OrganizationSetupLookupService.class);
    private final OrganizationAdminService adminService = mock(OrganizationAdminService.class);
    private final DefaultGovernanceDomainsService service =
            new DefaultGovernanceDomainsService(lookup, adminService);

    private OrganizationView view(boolean apis, boolean deployments, boolean accessRequests,
                                  boolean erasureRequests) {
        return new OrganizationView(ORG, "Acme", "acme", false, null, null, null, apis,
                deployments, accessRequests, erasureRequests, Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    void getReadsAllFourFlags() {
        when(lookup.governsApis(ORG)).thenReturn(true);
        when(lookup.governsDeployments(ORG)).thenReturn(false);
        when(lookup.offersAccessRequests(ORG)).thenReturn(false);
        when(lookup.offersErasureRequests(ORG)).thenReturn(true);

        assertThat(service.get(ORG)).isEqualTo(new GovernanceDomainsView(true, false, false, true));
    }

    @Test
    void updateWithoutSelfServiceFlagsLeavesThemUnchanged() {
        when(adminService.update(eq(ORG), any())).thenReturn(view(true, false, true, true));

        var result = service.update(ORG, true, false, null, null);

        assertThat(result).isEqualTo(new GovernanceDomainsView(true, false, true, true));
        var command = ArgumentCaptor.forClass(UpdateOrganizationCommand.class);
        verify(adminService).update(eq(ORG), command.capture());
        // A null in the command is "leave the stored value alone".
        assertThat(command.getValue().offersAccessRequests()).isNull();
        assertThat(command.getValue().offersErasureRequests()).isNull();
    }

    @Test
    void updateWritesOnlyTheFourFlagsAndReturnsThePersistedValues() {
        when(adminService.update(eq(ORG), any())).thenReturn(view(false, true, false, true));

        var result = service.update(ORG, false, true, false, true);

        assertThat(result).isEqualTo(new GovernanceDomainsView(false, true, false, true));
        var command = ArgumentCaptor.forClass(UpdateOrganizationCommand.class);
        verify(adminService).update(eq(ORG), command.capture());
        // Every quota/name field stays null so this path can never rename or re-quota a tenant.
        assertThat(command.getValue().name()).isNull();
        assertThat(command.getValue().maxDatasources()).isNull();
        assertThat(command.getValue().maxUsers()).isNull();
        assertThat(command.getValue().maxQueriesPerDay()).isNull();
        assertThat(command.getValue().governsApis()).isFalse();
        assertThat(command.getValue().governsDeployments()).isTrue();
        assertThat(command.getValue().offersAccessRequests()).isFalse();
        assertThat(command.getValue().offersErasureRequests()).isTrue();
    }
}
