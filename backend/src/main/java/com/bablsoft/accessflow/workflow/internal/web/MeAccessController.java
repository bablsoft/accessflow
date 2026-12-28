package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.workflow.api.MyAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The caller's own access (#1448). Open to any authenticated user because the subject is always the
 * principal: no handler takes a user id, and none may. Unlike the admin explorer, reading your own
 * access is not audited.
 */
@RestController
@RequestMapping("/api/v1/me/access")
@Tag(name = "My access", description = "The caller's own datasource access")
@RequiredArgsConstructor
class MeAccessController {

    private final MyAccessService myAccessService;

    @GetMapping
    @Operation(summary = "List the caller's own access",
            description = "Every active datasource the caller holds an unexpired grant on, with the "
                    + "merged capabilities, expiry and the grants they come from.")
    @ApiResponse(responseCode = "200", description = "The caller's access")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    MyAccessOverviewResponse overview(
            @AuthenticationPrincipal(expression = "userId") UUID userId,
            @AuthenticationPrincipal(expression = "organizationId") UUID organizationId) {
        return MyAccessOverviewResponse.from(myAccessService.overview(organizationId, userId));
    }

    @GetMapping("/datasources/{datasourceId}")
    @Operation(summary = "Get the caller's own access on one datasource",
            description = "Capabilities, scope, denials and row cap, with masked columns and "
                    + "row-filtered tables by name only.")
    @ApiResponse(responseCode = "200", description = "The caller's access on the datasource")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404",
            description = "No such datasource, or the caller holds no grant on it")
    MyDatasourceAccessDetailResponse datasource(
            @PathVariable UUID datasourceId,
            @AuthenticationPrincipal(expression = "userId") UUID userId,
            @AuthenticationPrincipal(expression = "organizationId") UUID organizationId) {
        return MyDatasourceAccessDetailResponse.from(
                myAccessService.datasource(organizationId, userId, datasourceId));
    }
}
