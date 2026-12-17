package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsChange;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatus;
import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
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
            new NetworkZoneSettingsChange(NetworkZoneSettings.defaults(), SAVED);

    private final NetworkZoneSettingsService settingsService = mock(NetworkZoneSettingsService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final AdminNetworkZoneController adminController =
            new AdminNetworkZoneController(settingsService, auditLogService);
    private final RequestAuditContext auditContext = new RequestAuditContext("172.20.0.7", "test-agent");

    @Test
    void getMapsTheStoredSettings() {
        when(settingsService.get(ORG)).thenReturn(SAVED);

        var response = adminController.get(authentication(ADMIN));

        assertThat(response.enabled()).isTrue();
        assertThat(response.restrictAdmins()).isFalse();
        assertThat(response.trustedProxies()).containsExactly("10.0.0.5");
        assertThat(response.zones()).containsExactly(new NetworkZoneSettingsResponse.Zone("dev",
                List.of("172.20.0.0/16"), List.of("DEVELOPMENT")));
        assertThat(response.unmatchedEnvironments()).containsExactly("UNSET");
        assertThat(response.updatedAt()).isEqualTo(SAVED.updatedAt());
        assertThat(response.version()).isEqualTo(2L);
    }

    @Test
    void updateSavesAndAuditsTheChange() {
        when(settingsService.update(eq(ORG), any(), eq(USER))).thenReturn(CHANGE);
        var request = new UpdateNetworkZoneSettingsRequest(true, false, List.of("10.0.0.5"),
                List.of(new UpdateNetworkZoneSettingsRequest.Zone("dev", List.of("172.20.0.0/16"),
                        List.of("DEVELOPMENT"))), List.of("UNSET"), 1L);

        var response = adminController.update(request, authentication(ADMIN), auditContext);

        assertThat(response.zones()).hasSize(1);
        var settingsCaptor = ArgumentCaptor.forClass(NetworkZoneSettings.class);
        verify(settingsService).update(eq(ORG), settingsCaptor.capture(), eq(USER));
        assertThat(settingsCaptor.getValue().zones().getFirst().name()).isEqualTo("dev");
        assertThat(settingsCaptor.getValue().version()).isEqualTo(1L);
        var entryCaptor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(entryCaptor.capture());
        var entry = entryCaptor.getValue();
        assertThat(entry.action()).isEqualTo(AuditAction.NETWORK_ZONE_SETTINGS_UPDATED);
        assertThat(entry.resourceType()).isEqualTo(AuditResourceType.NETWORK_ZONE_SETTINGS);
        assertThat(entry.actorId()).isEqualTo(USER);
        @SuppressWarnings("unchecked")
        var before = (Map<String, Object>) entry.metadata().get("before");
        @SuppressWarnings("unchecked")
        var after = (Map<String, Object>) entry.metadata().get("after");
        assertThat(before).containsEntry("enabled", false).containsEntry("trusted_proxies", List.of())
                .containsEntry("zones", List.of());
        assertThat(after).containsEntry("enabled", true).containsEntry("restrict_admins", false)
                .containsEntry("trusted_proxies", List.of("10.0.0.5"))
                .containsEntry("unmatched_environments", List.of("UNSET"))
                .containsEntry("zones", List.of(Map.of("name", "dev", "cidrs", List.of("172.20.0.0/16"),
                        "environments", List.of("DEVELOPMENT"))));
        assertThat(entry.ipAddress()).isEqualTo("172.20.0.7");
    }

    @Test
    void anAuditFailureDoesNotFailTheUpdate() {
        when(settingsService.update(eq(ORG), any(), eq(USER))).thenReturn(CHANGE);
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());
        var request = new UpdateNetworkZoneSettingsRequest(false, true, null, null, null, null);

        var response = adminController.update(request, authentication(ADMIN), auditContext);

        assertThat(response.enabled()).isTrue();
        var settingsCaptor = ArgumentCaptor.forClass(NetworkZoneSettings.class);
        verify(settingsService).update(eq(ORG), settingsCaptor.capture(), eq(USER));
        assertThat(settingsCaptor.getValue().zones()).isEmpty();
        assertThat(settingsCaptor.getValue().trustedProxies()).isEmpty();
    }

    @Test
    void meClassifiesTheServletRequest() {
        var statusService = mock(NetworkZoneStatusService.class);
        var controller = new NetworkZoneController(statusService);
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
