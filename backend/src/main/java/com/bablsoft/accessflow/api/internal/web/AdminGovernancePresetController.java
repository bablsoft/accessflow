package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.GovernancePresetService;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The quick-start governance presets, previewed for (#1434) and applied to (#1435) the caller's own
 * organization. The organization comes from the JWT only. A preset spans three admin surfaces, so the
 * caller needs the permission of each: the preview names existing objects from all of them, and
 * applying creates nothing the caller could not create by hand.
 */
@RestController
@RequestMapping("/api/v1/admin/governance-presets")
@PreAuthorize("hasAuthority('PERM_REVIEW_PLAN_MANAGE') and hasAuthority('PERM_ROUTING_POLICY_MANAGE')"
        + " and hasAuthority('PERM_SQL_REVIEW_MANAGE')")
@Tag(name = "Admin Governance Presets",
        description = "Quick-start review plan, routing policy and SQL review bundles")
@RequiredArgsConstructor
class AdminGovernancePresetController {

    private final GovernancePresetService governancePresetService;
    private final GovernancePresetAuditWriter auditWriter;

    @GetMapping
    @Operation(summary = "List the governance presets with what each would create or skip for the "
            + "caller's organization")
    @ApiResponse(responseCode = "200", description = "Every preset with its per-item preview")
    @ApiResponse(responseCode = "401", description = "Caller is not authenticated")
    @ApiResponse(responseCode = "403", description = "Caller lacks REVIEW_PLAN_MANAGE, "
            + "ROUTING_POLICY_MANAGE or SQL_REVIEW_MANAGE")
    GovernancePresetListResponse list(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return GovernancePresetListResponse.from(
                governancePresetService.preview(caller.organizationId()));
    }

    @PostMapping("/{key}/apply")
    @Operation(summary = "Create the objects of a governance preset the caller's organization does not "
            + "have yet, in one transaction")
    @ApiResponse(responseCode = "200", description = "Every item of the preset, created or skipped")
    @ApiResponse(responseCode = "401", description = "Caller is not authenticated")
    @ApiResponse(responseCode = "403", description = "Caller lacks REVIEW_PLAN_MANAGE, "
            + "ROUTING_POLICY_MANAGE or SQL_REVIEW_MANAGE")
    @ApiResponse(responseCode = "404", description = "No preset has this key")
    @ApiResponse(responseCode = "409", description = "A conflicting object was created at the same time, "
            + "or no routing priority is left; nothing was created")
    GovernancePresetApplyResponse apply(@PathVariable String key, Authentication authentication,
                                        RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        var result = governancePresetService.apply(caller.organizationId(), key);
        auditWriter.recordCreated(result, caller, auditContext);
        return GovernancePresetApplyResponse.from(result);
    }
}
