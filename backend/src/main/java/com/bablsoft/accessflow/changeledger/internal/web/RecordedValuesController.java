package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangePurgeService;
import com.bablsoft.accessflow.changeledger.api.RecordedValuesFilter;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/datasources/{datasourceId}/change-ledger/recorded-values")
@Tag(name = "Data Change Ledger",
        description = "Removing recorded row values before they expire (#1680)")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('PERM_RETENTION_POLICY_MANAGE')")
class RecordedValuesController {

    private final DataChangePurgeService purgeService;

    @GetMapping
    @Operation(summary = "Count the recorded values the datasource still holds, per table")
    @ApiResponse(responseCode = "200", description = "One item per recorded table name; never the values")
    @ApiResponse(responseCode = "400", description = "Malformed filter, or its start is after its end")
    @ApiResponse(responseCode = "403", description = "Caller lacks RETENTION_POLICY_MANAGE")
    @ApiResponse(responseCode = "404", description = "Datasource not found")
    RecordedValuesResponse recordedValues(@PathVariable UUID datasourceId,
                                          @RequestParam(required = false) Instant from,
                                          @RequestParam(required = false) Instant to,
                                          @RequestParam(name = "query_request_id", required = false)
                                          UUID queryRequestId,
                                          Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return RecordedValuesResponse.from(purgeService.recordedValues(datasourceId,
                caller.organizationId(), new RecordedValuesFilter(List.of(), from, to, queryRequestId)));
    }

    @PostMapping("/purge")
    @Operation(summary = "Permanently delete recorded values before they expire")
    @ApiResponse(responseCode = "200", description = "How much was deleted; zero when nothing matched")
    @ApiResponse(responseCode = "400", description = "Validation error, an unknown field, or a start after the end")
    @ApiResponse(responseCode = "403", description = "Caller lacks RETENTION_POLICY_MANAGE")
    @ApiResponse(responseCode = "404", description = "Datasource not found")
    PurgeRecordedValuesResponse purge(@PathVariable UUID datasourceId,
                                      @Valid @RequestBody PurgeRecordedValuesRequest body,
                                      Authentication authentication,
                                      RequestAuditContext auditContext) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return PurgeRecordedValuesResponse.from(purgeService.purge(datasourceId, caller.organizationId(),
                body.toFilter(), body.reason(), caller.userId(), auditContext));
    }
}
