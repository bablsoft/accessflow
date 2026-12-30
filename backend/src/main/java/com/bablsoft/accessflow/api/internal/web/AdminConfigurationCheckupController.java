package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.ConfigurationCheckupService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/configuration-checkup")
@PreAuthorize("hasAuthority('PERM_SETUP_PROGRESS_VIEW')")
@Tag(name = "Admin Configuration Checkup",
        description = "Read-only checks for broken or risky configuration (requires SETUP_PROGRESS_VIEW)")
@RequiredArgsConstructor
class AdminConfigurationCheckupController {

    private final ConfigurationCheckupService configurationCheckupService;

    @GetMapping
    @Operation(summary = "Run every configuration check for the caller's organization")
    @ApiResponse(responseCode = "200", description = "Result of every check, failed or not")
    @ApiResponse(responseCode = "401", description = "Caller is not authenticated")
    @ApiResponse(responseCode = "403", description = "Caller lacks SETUP_PROGRESS_VIEW")
    AdminConfigurationCheckupResponse get(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return AdminConfigurationCheckupResponse.from(
                configurationCheckupService.checkup(caller.organizationId()));
    }
}
