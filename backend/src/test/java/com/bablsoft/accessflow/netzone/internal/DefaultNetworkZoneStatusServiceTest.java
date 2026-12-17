package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultNetworkZoneStatusServiceTest {

    private final DefaultNetworkZoneSettingsService settings = mock(DefaultNetworkZoneSettingsService.class);
    private final DefaultNetworkZoneStatusService service = new DefaultNetworkZoneStatusService(settings);

    @Test
    void reportsTheResolvedClientAndWhetherTheRestrictionApplies() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, false));

        var analyst = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP),
                claims(UserRoleType.ANALYST));
        assertThat(analyst.enabled()).isTrue();
        assertThat(analyst.restricted()).isTrue();
        assertThat(analyst.remoteAddress()).as("the TCP peer is for network-zone managers only").isNull();
        assertThat(analyst.clientIp()).isEqualTo(TestZones.DEV_IP);
        assertThat(analyst.zone()).isEqualTo("dev");
        assertThat(analyst.allowedEnvironments()).containsExactly("DEVELOPMENT");

        var admin = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP),
                claims(UserRoleType.ADMIN));
        assertThat(admin.restricted()).isFalse();
        assertThat(admin.remoteAddress()).isEqualTo(TestZones.PROXY);
    }

    @Test
    void aCallerWithoutAnOrganizationIsUnrestricted() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "user@example.com", UserRoleType.ANALYST, null);

        var status = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP), claims);

        assertThat(status.enabled()).isFalse();
        assertThat(status.restricted()).isFalse();
        assertThat(status.clientIp()).isEqualTo(TestZones.PROXY);
        assertThat(status.zone()).isNull();
        verifyNoInteractions(settings);
    }

    @Test
    void disabledSettingsRestrictNobody() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(false, true));

        var status = service.status("172.30.0.10", List.of(), claims(UserRoleType.ANALYST));

        assertThat(status.enabled()).isFalse();
        assertThat(status.restricted()).isFalse();
    }

    private static JwtClaims claims(UserRoleType role) {
        return JwtClaims.forSystemRole(UUID.randomUUID(), "user@example.com", role, UUID.randomUUID());
    }
}
