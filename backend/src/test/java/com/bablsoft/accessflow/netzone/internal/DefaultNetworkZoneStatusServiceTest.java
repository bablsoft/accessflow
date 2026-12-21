package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneClient;
import com.bablsoft.accessflow.netzone.api.NetworkZoneConnectionService;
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
    private final NetworkZoneConnectionService connections = mock(NetworkZoneConnectionService.class);
    private final DefaultNetworkZoneStatusService service = new DefaultNetworkZoneStatusService(settings, connections);

    @Test
    void currentClassifiesTheClientOfTheRequestOnThisThread() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, false));
        when(connections.currentClient()).thenReturn(
                new NetworkZoneClient(TestZones.PROXY, List.of(TestZones.DEV_IP)));

        var admin = service.current(claims(UserRoleType.ADMIN));

        assertThat(admin.remoteAddress()).isEqualTo(TestZones.PROXY);
        assertThat(admin.clientIp()).isEqualTo(TestZones.DEV_IP);
        assertThat(admin.zone()).isEqualTo("dev");
    }

    @Test
    void currentWithAnUnreadablePeerReachesNothing() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, true));
        when(connections.currentClient()).thenReturn(new NetworkZoneClient(null, List.of()));

        var admin = service.current(claims(UserRoleType.ADMIN));

        assertThat(admin.clientIp()).isNull();
        assertThat(admin.allowedEnvironments()).isEmpty();
    }

    @Test
    void reportsTheResolvedClientAndWhetherTheRestrictionApplies() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, false));

        var analyst = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP),
                claims(UserRoleType.ANALYST));
        assertThat(analyst.enabled()).isTrue();
        assertThat(analyst.restricted()).isTrue();
        assertThat(analyst.remoteAddress()).as("addresses are for network-zone managers only").isNull();
        assertThat(analyst.clientIp()).isNull();
        assertThat(analyst.zone()).isEqualTo("dev");
        assertThat(analyst.allowedEnvironments()).containsExactly("DEVELOPMENT");
        assertThat(analyst.forwardedForIgnored()).isNull();

        var admin = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP),
                claims(UserRoleType.ADMIN));
        assertThat(admin.restricted()).isFalse();
        assertThat(admin.remoteAddress()).isEqualTo(TestZones.PROXY);
        assertThat(admin.clientIp()).isEqualTo(TestZones.DEV_IP);
        assertThat(admin.zone()).as("a manager sees the classification even when it does not bind them")
                .isEqualTo("dev");
        assertThat(admin.forwardedForIgnored()).as("the header came through a trusted proxy").isFalse();
    }

    @Test
    void tellsManagersWhenAForwardedHeaderWasIgnored() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, true));

        var untrustedPeer = service.status("192.0.2.10", List.of(TestZones.DEV_IP), claims(UserRoleType.ADMIN));
        var direct = service.status("192.0.2.10", List.of(" "), claims(UserRoleType.ADMIN));

        assertThat(untrustedPeer.forwardedForIgnored()).isTrue();
        assertThat(untrustedPeer.clientIp()).isEqualTo("192.0.2.10");
        assertThat(direct.forwardedForIgnored()).isFalse();
    }

    @Test
    void aCallerWithoutAnOrganizationIsUnrestricted() {
        var claims = JwtClaims.forSystemRole(UUID.randomUUID(), "user@example.com", UserRoleType.ANALYST, null);

        var status = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP), claims);

        assertThat(status.enabled()).isFalse();
        assertThat(status.restricted()).isFalse();
        assertThat(status.clientIp()).isNull();
        assertThat(status.zone()).isNull();
        verifyNoInteractions(settings);
    }

    @Test
    void disabledSettingsRestrictNobodyAndShowAnOrdinaryUserNoClassification() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(false, true));

        var status = service.status("172.30.0.10", List.of(), claims(UserRoleType.ANALYST));

        assertThat(status.enabled()).isFalse();
        assertThat(status.restricted()).isFalse();
        assertThat(status.zone()).isNull();
        assertThat(status.allowedEnvironments()).isEmpty();
    }

    @Test
    void anExemptAdminWithoutTheManagePermissionSeesNoClassification() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, false));
        var admin = claims(UserRoleType.ADMIN);
        var withoutManage = new JwtClaims(admin.userId(), admin.email(), admin.role(), admin.roleId(),
                admin.roleName(), java.util.Set.of(), admin.organizationId(), admin.platformAdmin());

        var status = service.status(TestZones.PROXY, List.of(TestZones.DEV_IP), withoutManage);

        assertThat(status.enabled()).isTrue();
        assertThat(status.restricted()).isFalse();
        assertThat(status.zone()).isNull();
        assertThat(status.clientIp()).isNull();
    }

    @Test
    void anUnknownPeerReachesNothing() {
        when(settings.compiled(any())).thenReturn(TestZones.compiled(true, true));

        var manager = service.status(null, List.of(TestZones.DEV_IP), claims(UserRoleType.ADMIN));
        var analyst = service.status(null, List.of(TestZones.DEV_IP), claims(UserRoleType.ANALYST));

        assertThat(manager.remoteAddress()).isNull();
        assertThat(manager.clientIp()).isNull();
        assertThat(manager.allowedEnvironments()).isEmpty();
        assertThat(manager.forwardedForIgnored()).isFalse();
        assertThat(analyst.allowedEnvironments()).isEmpty();
    }

    private static JwtClaims claims(UserRoleType role) {
        return JwtClaims.forSystemRole(UUID.randomUUID(), "user@example.com", role, UUID.randomUUID());
    }
}
