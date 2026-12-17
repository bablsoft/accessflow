package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsChange;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Organization network-zone settings (#1423), behind the dedicated {@code NETWORK_ZONE_MANAGE} permission. */
@RestController
@RequestMapping("/api/v1/admin/network-zones")
@PreAuthorize("hasAuthority('PERM_NETWORK_ZONE_MANAGE')")
@Tag(name = "Network zones", description = "Restrict datasources by client network")
class AdminNetworkZoneController {

    private static final Logger log = LoggerFactory.getLogger(AdminNetworkZoneController.class);

    private final NetworkZoneSettingsService settingsService;
    private final AuditLogService auditLogService;

    AdminNetworkZoneController(NetworkZoneSettingsService settingsService, AuditLogService auditLogService) {
        this.settingsService = settingsService;
        this.auditLogService = auditLogService;
    }

    @GetMapping
    @Operation(summary = "Return the organization's network-zone settings")
    @ApiResponse(responseCode = "200", description = "Current settings (defaults when never saved)")
    @ApiResponse(responseCode = "403", description = "Caller lacks NETWORK_ZONE_MANAGE")
    NetworkZoneSettingsResponse get(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return NetworkZoneSettingsResponse.from(settingsService.get(caller.organizationId()));
    }

    @PutMapping
    @Operation(summary = "Replace the organization's network-zone settings")
    @ApiResponse(responseCode = "200", description = "Saved; applies on this replica from the next request, "
            + "on other replicas within 30 seconds")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "403", description = "Caller lacks NETWORK_ZONE_MANAGE")
    @ApiResponse(responseCode = "409", description = "Stale version: the settings changed since they were read")
    @ApiResponse(responseCode = "422",
            description = "Malformed CIDR, unknown environment, bad zone name or a CIDR shared by two zones")
    NetworkZoneSettingsResponse update(@Valid @RequestBody UpdateNetworkZoneSettingsRequest request,
                                       Authentication authentication,
                                       RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var change = settingsService.update(caller.organizationId(), request.toSettings(), caller.userId());
        recordAudit(caller, auditContext, change);
        return NetworkZoneSettingsResponse.from(change.current());
    }

    private void recordAudit(JwtClaims caller, RequestAuditContext auditContext, NetworkZoneSettingsChange change) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("before", snapshot(change.previous()));
        metadata.put("after", snapshot(change.current()));
        try {
            auditLogService.record(new AuditEntry(AuditAction.NETWORK_ZONE_SETTINGS_UPDATED,
                    AuditResourceType.NETWORK_ZONE_SETTINGS, caller.organizationId(), caller.organizationId(),
                    caller.userId(), metadata, auditContext.ipAddress(), auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for NETWORK_ZONE_SETTINGS_UPDATED on organization {}",
                    caller.organizationId(), ex);
        }
    }

    /** The whole effective configuration, so the audit trail can say who widened or narrowed what. */
    private static Map<String, Object> snapshot(NetworkZoneSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("enabled", settings.enabled());
        values.put("restrict_admins", settings.restrictAdmins());
        values.put("trusted_proxies", settings.trustedProxies());
        values.put("zones", settings.zones().stream()
                .map(z -> Map.of("name", z.name(), "cidrs", z.cidrs(), "environments", z.environments()))
                .toList());
        values.put("unmatched_environments", settings.unmatchedEnvironments());
        return values;
    }
}
