package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettingsService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/datasources/{datasourceId}/change-ledger")
@Tag(name = "Data Change Ledger",
        description = "Per-datasource recording of the row values an UPDATE or DELETE changed (#1656)")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('PERM_RETENTION_POLICY_MANAGE')")
class ChangeLedgerSettingsController {

    private final ChangeLedgerSettingsService settingsService;

    @GetMapping
    @Operation(summary = "Get the datasource's change-ledger settings (defaults when never configured)")
    @ApiResponse(responseCode = "200", description = "Current or default settings")
    @ApiResponse(responseCode = "403", description = "Caller lacks RETENTION_POLICY_MANAGE")
    @ApiResponse(responseCode = "404", description = "Datasource not found")
    ChangeLedgerSettingsResponse get(@PathVariable UUID datasourceId, Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return ChangeLedgerSettingsResponse.from(
                settingsService.get(datasourceId, caller.organizationId()));
    }

    @PutMapping
    @Operation(summary = "Replace the datasource's change-ledger settings")
    @ApiResponse(responseCode = "200", description = "Updated settings")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "403", description = "Caller lacks RETENTION_POLICY_MANAGE")
    @ApiResponse(responseCode = "404", description = "Datasource not found")
    @ApiResponse(responseCode = "409", description = "The settings changed since they were read")
    @ApiResponse(responseCode = "422", description = "The datasource's engine cannot be recorded")
    ChangeLedgerSettingsResponse update(@PathVariable UUID datasourceId,
                                        @Valid @RequestBody UpdateChangeLedgerSettingsRequest body,
                                        Authentication authentication,
                                        RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return ChangeLedgerSettingsResponse.from(settingsService.update(datasourceId,
                caller.organizationId(), body.toCommand(), caller.userId(), auditContext));
    }
}
