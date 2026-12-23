package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationAdminService;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The operation is a query parameter because an operation id may contain slashes. */
@RestController
@RequestMapping("/api/v1/api-connectors/{connectorId}/operations")
@Tag(name = "API Pagination", description = "How the pages of a governed API operation are followed")
@RequiredArgsConstructor
class ApiOperationPaginationController {

    private final ApiOperationPaginationAdminService paginationService;
    private final ApiConnectorAdminService connectorService;
    private final ApiGovAuditWriter auditWriter;
    private final MessageSource messageSource;

    @GetMapping("/pagination")
    @Operation(summary = "The pagination config that applies to an operation, and where it comes from")
    @ApiResponse(responseCode = "200", description = "Resolved config; source NONE when there is none")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    ResolvedApiPaginationResponse get(@PathVariable UUID connectorId,
                                      @RequestParam("operation_id") String operationId,
                                      Authentication authentication) {
        var caller = claims(authentication);
        // Same visibility as the operation catalog.
        if (!caller.has(Permission.QUERY_ADMIN)) {
            connectorService.getForUser(connectorId, caller.organizationId(), caller.userId());
        }
        return ResolvedApiPaginationResponse.from(operationId,
                paginationService.resolve(connectorId, caller.organizationId(), operationId));
    }

    @PutMapping("/pagination")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Create or replace an operation's own pagination config")
    @ApiResponse(responseCode = "200", description = "Config stored")
    @ApiResponse(responseCode = "400", description = "Unknown field, unreadable body or no operation_id")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    @ApiResponse(responseCode = "422", description = "Config invalid for its strategy, or unknown operation")
    ApiOperationPaginationResponse put(@PathVariable UUID connectorId,
                                       @RequestParam("operation_id") String operationId,
                                       @Valid @RequestBody ApiPaginationConfigRequest body,
                                       Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = paginationService.upsert(connectorId, caller.organizationId(), operationId,
                body.toConfig());
        auditWriter.record(AuditAction.API_CONNECTOR_PAGINATION_UPDATED, AuditResourceType.API_CONNECTOR,
                connectorId, caller, metadata(operationId, view.config()), auditContext);
        return ApiOperationPaginationResponse.from(view);
    }

    @DeleteMapping("/pagination")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Remove an operation's own pagination config, so the connector default applies")
    @ApiResponse(responseCode = "204", description = "Removed, or there was none")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    void delete(@PathVariable UUID connectorId, @RequestParam("operation_id") String operationId,
                Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        if (paginationService.delete(connectorId, caller.organizationId(), operationId)) {
            auditWriter.record(AuditAction.API_CONNECTOR_PAGINATION_DELETED,
                    AuditResourceType.API_CONNECTOR, connectorId, caller,
                    Map.of("operation_id", operationId), auditContext);
        }
    }

    @GetMapping("/pagination-overrides")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "List every per-operation pagination config of a connector, orphaned ones included")
    @ApiResponse(responseCode = "200", description = "Per-operation configs")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    List<ApiOperationPaginationResponse> list(@PathVariable UUID connectorId, Authentication authentication) {
        return paginationService.list(connectorId, claims(authentication).organizationId()).stream()
                .map(ApiOperationPaginationResponse::from)
                .toList();
    }

    /** An unknown {@code strategy} or a non-numeric size. Nothing maps this globally, so it would be a 500. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        return badRequest("error.api_pagination.body_unreadable");
    }

    /** {@code operation_id} is the only request parameter. */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ProblemDetail handleMissingParameter(MissingServletRequestParameterException ex) {
        return badRequest("error.api_pagination.operation_required");
    }

    /** {@code items_path} decides which masks match and {@code max_pages} how much is fetched. */
    private static Map<String, Object> metadata(String operationId, ApiPaginationConfig config) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("operation_id", operationId);
        metadata.put("strategy", config.strategy().name());
        if (config.itemsPath() != null) {
            metadata.put("items_path", config.itemsPath());
        }
        if (config.maxPages() != null) {
            metadata.put("max_pages", config.maxPages());
        }
        return metadata;
    }

    private ProblemDetail badRequest(String key) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                messageSource.getMessage(key, null, LocaleContextHolder.getLocale()));
        problem.setProperty("error", "VALIDATION_ERROR");
        problem.setProperty("timestamp", Instant.now().toString());
        return problem;
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }
}
