package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Organization network-zone settings (#1423), behind the dedicated {@code NETWORK_ZONE_MANAGE} permission. */
@RestController
@RequestMapping("/api/v1/admin/network-zones")
@PreAuthorize("hasAuthority('PERM_NETWORK_ZONE_MANAGE')")
@Tag(name = "Network zones", description = "Restrict datasources by client network")
class AdminNetworkZoneController {

    private final NetworkZoneSettingsService settingsService;

    AdminNetworkZoneController(NetworkZoneSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping
    @Operation(summary = "Return the organization's network-zone settings")
    @ApiResponse(responseCode = "200", description = "Current settings (defaults when never saved) with any warnings")
    @ApiResponse(responseCode = "403", description = "Caller lacks NETWORK_ZONE_MANAGE")
    NetworkZoneSettingsResponse get(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var settings = settingsService.get(caller.organizationId());
        return NetworkZoneSettingsResponse.from(settings, settingsService.warnings(settings));
    }

    @PutMapping
    @Operation(summary = "Replace the organization's network-zone settings")
    @ApiResponse(responseCode = "200", description = "Saved and audited; applies on this replica once committed, "
            + "on other replicas within 30 seconds. Very broad trusted proxies come back in warnings")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "403", description = "Caller lacks NETWORK_ZONE_MANAGE")
    @ApiResponse(responseCode = "409", description = "Stale version: the settings changed since they were read")
    @ApiResponse(responseCode = "422",
            description = "Malformed CIDR, unknown environment, bad zone name, a CIDR shared by two zones "
                    + "or trusted proxies that together cover every IPv4 or IPv6 address")
    NetworkZoneSettingsResponse update(@Valid @RequestBody UpdateNetworkZoneSettingsRequest request,
                                       Authentication authentication,
                                       RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var change = settingsService.update(caller.organizationId(), request.toSettings(), caller.userId(),
                auditContext);
        return NetworkZoneSettingsResponse.from(change.current(), change.warnings());
    }
}
