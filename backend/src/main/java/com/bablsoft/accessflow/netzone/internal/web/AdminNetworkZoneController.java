package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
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
import java.util.Map;

/** Organization network-zone settings (#1423), behind the same permission as sign-in configuration. */
@RestController
@RequestMapping("/api/v1/admin/network-zones")
@PreAuthorize("hasAuthority('PERM_SSO_CONFIGURE')")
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
    @ApiResponse(responseCode = "403", description = "Caller lacks SSO_CONFIGURE")
    NetworkZoneSettingsResponse get(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return NetworkZoneSettingsResponse.from(settingsService.get(caller.organizationId()));
    }

    @PutMapping
    @Operation(summary = "Replace the organization's network-zone settings")
    @ApiResponse(responseCode = "200", description = "Saved; applies from the next request")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "403", description = "Caller lacks SSO_CONFIGURE")
    @ApiResponse(responseCode = "422", description = "Malformed CIDR, unknown environment or bad zone name")
    NetworkZoneSettingsResponse update(@Valid @RequestBody UpdateNetworkZoneSettingsRequest request,
                                       Authentication authentication,
                                       RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var saved = settingsService.update(caller.organizationId(), request.toSettings(), caller.userId());
        recordAudit(caller, auditContext, saved);
        return NetworkZoneSettingsResponse.from(saved);
    }

    private void recordAudit(JwtClaims caller, RequestAuditContext auditContext, NetworkZoneSettings saved) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("enabled", saved.enabled());
        metadata.put("restrict_admins", saved.restrictAdmins());
        metadata.put("zone_count", saved.zones().size());
        metadata.put("trusted_proxy_count", saved.trustedProxies().size());
        try {
            auditLogService.record(new AuditEntry(AuditAction.NETWORK_ZONE_SETTINGS_UPDATED,
                    AuditResourceType.NETWORK_ZONE_SETTINGS, caller.organizationId(), caller.organizationId(),
                    caller.userId(), metadata, auditContext.ipAddress(), auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for NETWORK_ZONE_SETTINGS_UPDATED on organization {}",
                    caller.organizationId(), ex);
        }
    }
}
