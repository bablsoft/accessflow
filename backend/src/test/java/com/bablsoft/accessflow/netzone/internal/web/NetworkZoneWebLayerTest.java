package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsChange;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsWarning;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneClientAddress;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneWebLayerTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final JwtClaims ADMIN = JwtClaims.forSystemRole(USER, "admin@example.com", UserRoleType.ADMIN, ORG);
    private static final NetworkZoneSettings SAVED = new NetworkZoneSettings(true, false, List.of("10.0.0.5"),
            List.of(new NetworkZoneRule("dev", List.of("172.20.0.0/16"), List.of("DEVELOPMENT"))),
            List.of("UNSET"), Instant.parse("2026-12-15T00:00:00Z"), 2L);
    private static final NetworkZoneSettingsChange CHANGE =
            new NetworkZoneSettingsChange(NetworkZoneSettings.defaults(), SAVED,
                    List.of(new NetworkZoneSettingsWarning("TRUSTED_PROXY_BROAD", "10.0.0.0/7")));

    private final NetworkZoneSettingsService settingsService = mock(NetworkZoneSettingsService.class);
    private final AdminNetworkZoneController adminController = new AdminNetworkZoneController(settingsService);
    private final RequestAuditContext auditContext = new RequestAuditContext("172.20.0.7", "test-agent");

    @Test
    void getMapsTheStoredSettings() {
        when(settingsService.get(ORG)).thenReturn(SAVED);
        when(settingsService.warnings(SAVED)).thenReturn(List.of());

        var response = adminController.get(authentication(ADMIN));

        assertThat(response.enabled()).isTrue();
        assertThat(response.restrictAdmins()).isFalse();
        assertThat(response.trustedProxies()).containsExactly("10.0.0.5");
        assertThat(response.zones()).containsExactly(new NetworkZoneSettingsResponse.Zone("dev",
                List.of("172.20.0.0/16"), List.of("DEVELOPMENT")));
        assertThat(response.unmatchedEnvironments()).containsExactly("UNSET");
        assertThat(response.updatedAt()).isEqualTo(SAVED.updatedAt());
        assertThat(response.version()).isEqualTo(2L);
        assertThat(response.warnings()).isEmpty();
    }

    @Test
    void updatePassesTheSettingsAndTheAuditContextToTheService() {
        when(settingsService.update(eq(ORG), any(), eq(USER), eq(auditContext))).thenReturn(CHANGE);
        var request = new UpdateNetworkZoneSettingsRequest(true, false, List.of("10.0.0.5"),
                List.of(new UpdateNetworkZoneSettingsRequest.Zone("dev", List.of("172.20.0.0/16"),
                        List.of("DEVELOPMENT"))), List.of("UNSET"), 1L);

        var response = adminController.update(request, authentication(ADMIN), auditContext);

        assertThat(response.zones()).hasSize(1);
        assertThat(response.warnings()).containsExactly(
                new NetworkZoneSettingsResponse.Warning("TRUSTED_PROXY_BROAD", "10.0.0.0/7"));
        var settingsCaptor = ArgumentCaptor.forClass(NetworkZoneSettings.class);
        verify(settingsService).update(eq(ORG), settingsCaptor.capture(), eq(USER), eq(auditContext));
        assertThat(settingsCaptor.getValue().zones().getFirst().name()).isEqualTo("dev");
        assertThat(settingsCaptor.getValue().version()).isEqualTo(1L);
    }

    @Test
    void updateDefaultsMissingListsToEmpty() {
        when(settingsService.update(eq(ORG), any(), eq(USER), eq(auditContext))).thenReturn(CHANGE);
        var request = new UpdateNetworkZoneSettingsRequest(false, true, null, null, null, null);

        adminController.update(request, authentication(ADMIN), auditContext);

        var settingsCaptor = ArgumentCaptor.forClass(NetworkZoneSettings.class);
        verify(settingsService).update(eq(ORG), settingsCaptor.capture(), eq(USER), eq(auditContext));
        assertThat(settingsCaptor.getValue().zones()).isEmpty();
        assertThat(settingsCaptor.getValue().trustedProxies()).isEmpty();
    }

    @Test
    void meClassifiesTheServletRequest() {
        var statusService = mock(NetworkZoneStatusService.class);
        var controller = new NetworkZoneController(statusService,
                new NetworkZoneClientAddress(new MockEnvironment()));
        var servletRequest = new MockHttpServletRequest();
        servletRequest.setRemoteAddr("10.0.0.5");
        servletRequest.addHeader("X-Forwarded-For", "172.20.0.7");
        when(statusService.status("10.0.0.5", List.of("172.20.0.7"), ADMIN)).thenReturn(
                new NetworkZoneStatus(true, true, "10.0.0.5", "172.20.0.7", "dev", Set.of("TEST", "DEVELOPMENT"),
                        false));

        var response = controller.me(servletRequest, authentication(ADMIN));

        assertThat(response.enabled()).isTrue();
        assertThat(response.restricted()).isTrue();
        assertThat(response.remoteAddress()).isEqualTo("10.0.0.5");
        assertThat(response.clientIp()).isEqualTo("172.20.0.7");
        assertThat(response.zone()).isEqualTo("dev");
        assertThat(response.allowedEnvironments()).containsExactly("DEVELOPMENT", "TEST");
        assertThat(response.forwardedForIgnored()).isFalse();
    }

    @Test
    void meReportsAnUnknownPeerWhenForwardedHeadersAreAppliedWithoutThePeerValve() {
        var statusService = mock(NetworkZoneStatusService.class);
        var environment = new MockEnvironment().withProperty("server.forward-headers-strategy", "native");
        var controller = new NetworkZoneController(statusService, new NetworkZoneClientAddress(environment));
        var servletRequest = new MockHttpServletRequest();
        servletRequest.setRemoteAddr("172.20.0.7");
        var unknown = new NetworkZoneStatus(true, true, null, null, null, Set.of(), null);
        when(statusService.status(null, List.of(), ADMIN)).thenReturn(unknown);

        var response = controller.me(servletRequest, authentication(ADMIN));

        assertThat(response.clientIp()).isNull();
        assertThat(response.allowedEnvironments()).isEmpty();
    }

    @Test
    void invalidSettingsBecomeALocalized422() {
        var messages = new StaticMessageSource();
        messages.addMessage("error.network_zone.invalid_cidr", Locale.getDefault(), "Bad CIDR: {0}");
        messages.addMessage("error.network_zone.invalid_cidr", Locale.ENGLISH, "Bad CIDR: {0}");
        var handler = new NetworkZoneExceptionHandler(messages);

        var problem = handler.handleInvalid(new NetworkZoneSettingsInvalidException("INVALID_CIDR", "1.2.3.4/40"));

        assertThat(problem.getStatus()).isEqualTo(422);
        assertThat(problem.getDetail()).isEqualTo("Bad CIDR: 1.2.3.4/40");
        assertThat(problem.getProperties()).containsEntry("error", "NETWORK_ZONE_SETTINGS_INVALID")
                .containsEntry("reason", "INVALID_CIDR").containsEntry("value", "1.2.3.4/40")
                .containsKey("timestamp");
    }

    @Test
    void aStaleWriteBecomesALocalized409() {
        var messages = new StaticMessageSource();
        messages.addMessage("error.network_zone_concurrent_update", Locale.getDefault(), "Reload");
        messages.addMessage("error.network_zone_concurrent_update", Locale.ENGLISH, "Reload");
        var handler = new NetworkZoneExceptionHandler(messages);

        var problem = handler.handleConcurrentUpdate(new NetworkZoneSettingsConcurrentUpdateException());

        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getDetail()).isEqualTo("Reload");
        assertThat(problem.getProperties()).containsEntry("error", "NETWORK_ZONE_SETTINGS_CONCURRENT_UPDATE")
                .containsKey("timestamp");
    }

    private static UsernamePasswordAuthenticationToken authentication(JwtClaims claims) {
        return new UsernamePasswordAuthenticationToken(claims, null, List.of());
    }
}
