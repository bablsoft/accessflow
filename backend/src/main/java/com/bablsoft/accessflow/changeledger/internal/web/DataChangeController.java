package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.changeledger.api.DataChangeLedgerService;
import com.bablsoft.accessflow.changeledger.api.DataChangeViewer;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/queries/{queryId}/data-changes")
@Tag(name = "Data Change Ledger",
        description = "The row values an executed UPDATE or DELETE changed (#1656)")
@RequiredArgsConstructor
class DataChangeController {

    private final DataChangeLedgerService ledgerService;

    @GetMapping
    @Operation(summary = "List the statements recorded for a query, without row values")
    @ApiResponse(responseCode = "200", description = "Recorded statements; empty when none were")
    @ApiResponse(responseCode = "404", description = "Query not found, or not readable by the caller")
    DataChangeLogResponse list(@PathVariable UUID queryId, Authentication authentication) {
        return DataChangeLogResponse.from(ledgerService.listForQuery(queryId, viewer(authentication)));
    }

    @GetMapping("/{entryId}")
    @Operation(summary = "Page through the before and after rows of one recorded statement")
    @ApiResponse(responseCode = "200", description = "One page of rows, masked as for the submitter")
    @ApiResponse(responseCode = "403", description = "Caller may read the query but not the row values")
    @ApiResponse(responseCode = "404", description = "Query or recorded statement not found")
    @ApiResponse(responseCode = "409", description = "Caller is the submitter and has used up a data budget")
    DataChangeRowsResponse rows(@PathVariable UUID queryId, @PathVariable UUID entryId,
                                @RequestParam(defaultValue = "0") int page,
                                @RequestParam(defaultValue = "20") int size,
                                Authentication authentication, RequestAuditContext auditContext) {
        return DataChangeRowsResponse.from(
                ledgerService.rows(queryId, entryId, viewer(authentication), page, size, auditContext));
    }

    private static DataChangeViewer viewer(Authentication authentication) {
        var caller = (JwtClaims) authentication.getPrincipal();
        return new DataChangeViewer(caller.userId(), caller.organizationId(), caller.permissions());
    }
}
