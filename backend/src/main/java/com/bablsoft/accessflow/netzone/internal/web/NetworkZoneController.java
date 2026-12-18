package com.bablsoft.accessflow.netzone.internal.web;

import com.bablsoft.accessflow.netzone.api.NetworkZoneStatusService;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneClientAddress;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Lets a signed-in user see which network zone the server put their request in. */
@RestController
@RequestMapping("/api/v1/network-zone")
@PreAuthorize("isAuthenticated()")
@Tag(name = "Network zones", description = "Client network classification")
class NetworkZoneController {

    private final NetworkZoneStatusService statusService;
    private final NetworkZoneClientAddress clientAddress;

    NetworkZoneController(NetworkZoneStatusService statusService, NetworkZoneClientAddress clientAddress) {
        this.statusService = statusService;
        this.clientAddress = clientAddress;
    }

    @GetMapping("/me")
    @Operation(summary = "Return the caller's client IP, matched zone and reachable environments",
            description = "Addresses and the classification of an unrestricted caller are returned only to "
                    + "NETWORK_ZONE_MANAGE holders")
    @ApiResponse(responseCode = "200", description = "How the server classified this request")
    @ApiResponse(responseCode = "401", description = "Caller is not authenticated")
    NetworkZoneStatusResponse me(HttpServletRequest request, Authentication authentication) {
        var observed = clientAddress.read(request);
        return NetworkZoneStatusResponse.from(statusService.status(
                observed.map(NetworkZoneClientAddress.Observed::peer).orElse(null),
                observed.map(NetworkZoneClientAddress.Observed::forwardedFor).orElse(List.of()),
                (JwtClaims) authentication.getPrincipal()));
    }
}
