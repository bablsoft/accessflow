package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.apigov.api.ApiConnectorAdminService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorHealthService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorUsageService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorVariableLookupService;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.SecretResolutionService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/api-connectors")
@Tag(name = "API Connectors", description = "Register and govern outbound API targets")
@RequiredArgsConstructor
class ApiConnectorController {

    private final ApiConnectorAdminService service;
    private final ApiConnectorHealthService healthService;
    private final ApiConnectorVariableLookupService variableLookupService;
    private final ApiGovAuditWriter auditWriter;
    private final ApiConnectorUsageService usageService;
    private final SecretResolutionService secretResolutionService;
    private final MessageSource messageSource;

    @GetMapping
    @Operation(summary = "List API connectors (admins see all; others see granted connectors), "
            + "optionally filtered by name")
    @ApiResponse(responseCode = "200", description = "Page of connectors")
    @ApiResponse(responseCode = "400", description = "q is longer than 100 characters")
    ApiConnectorPageResponse list(
            Authentication authentication,
            @Parameter(description = "Keep only connectors whose name contains this text (case-insensitive)")
            @RequestParam(required = false)
            @Size(max = 100, message = "{validation.search_query_size}") String q,
            Pageable pageable) {
        var caller = claims(authentication);
        var pageRequest = SpringPageableAdapter.toPageRequest(pageable);
        var page = isAdmin(caller)
                ? service.listForAdmin(caller.organizationId(), q, pageRequest)
                : service.listForUser(caller.organizationId(), caller.userId(), q, pageRequest);
        return ApiConnectorPageResponse.from(page, caller.has(Permission.API_CONNECTOR_MANAGE));
    }

    @GetMapping("/secret-providers")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "List the external secret-store providers enabled in this deployment")
    @ApiResponse(responseCode = "200", description = "Enabled providers, in stable order")
    @ApiResponse(responseCode = "403", description = "Caller lacks API_CONNECTOR_MANAGE")
    ApiConnectorSecretProvidersResponse listSecretProviders() {
        return new ApiConnectorSecretProvidersResponse(secretResolutionService.enabledProviders());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an API connector")
    @ApiResponse(responseCode = "200", description = "Connector")
    @ApiResponse(responseCode = "404", description = "Connector not found or not accessible")
    ApiConnectorResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        var view = isAdmin(caller)
                ? service.getForAdmin(id, caller.organizationId())
                : service.getForUser(id, caller.organizationId(), caller.userId());
        return ApiConnectorResponse.from(view, caller.has(Permission.API_CONNECTOR_MANAGE));
    }

    @GetMapping("/{id}/usage")
    @Operation(summary = "Read a connector's usage and month-to-date spend (#973)",
            description = "Daily calls, failed and throttled calls and spend between from and to "
                    + "(UTC dates, inclusive; default the current month, at most 92 days). Admins "
                    + "see the whole connector; a granted user sees only their own daily rows. "
                    + "Month-to-date spend and budget percentage are connector-wide.")
    @ApiResponse(responseCode = "200", description = "Usage")
    @ApiResponse(responseCode = "404", description = "Connector not found or not accessible")
    @ApiResponse(responseCode = "422", description = "Invalid date range (API_USAGE_RANGE_INVALID)")
    ApiConnectorUsageResponse usage(@PathVariable UUID id,
                                    @RequestParam(required = false)
                                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam(required = false)
                                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                    Authentication authentication) {
        var caller = claims(authentication);
        var view = usageService.usage(id, caller.organizationId(),
                isAdmin(caller) ? null : caller.userId(), from, to);
        return ApiConnectorUsageResponse.from(view);
    }

    @GetMapping("/{id}/variables/summary")
    @Operation(summary = "List a connector's dynamic variables, projected to the submitter-safe fields",
            description = "Lets the request composer show which {{name}} placeholders are available and "
                    + "which may be overridden per request. Carries no expression, algorithm or "
                    + "secret — a submitter may reference a signature variable but must never learn "
                    + "how it is computed. Admin CRUD lives under /variables (AF-613).")
    @ApiResponse(responseCode = "200", description = "Variable summaries, in evaluation order")
    @ApiResponse(responseCode = "404", description = "Connector not found or not accessible")
    ApiConnectorVariableSummaryListResponse variableSummaries(@PathVariable UUID id,
                                                              Authentication authentication) {
        var caller = claims(authentication);
        // Reuses the same connector visibility check as GET /{id} — a caller who cannot see the
        // connector must not learn its variable names either.
        if (isAdmin(caller)) {
            service.getForAdmin(id, caller.organizationId());
        } else {
            service.getForUser(id, caller.organizationId(), caller.userId());
        }
        var summaries = variableLookupService.summariesForConnector(id, caller.organizationId())
                .stream()
                .map(ApiConnectorVariableSummaryResponse::from)
                .toList();
        return new ApiConnectorVariableSummaryListResponse(summaries);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Create an API connector "
            + "(OAuth2 token-sourcing fields apply when auth_method=OAUTH2_CLIENT_CREDENTIALS; "
            + "secrets are write-only and never returned)")
    @ApiResponse(responseCode = "201", description = "Connector created")
    @ApiResponse(responseCode = "409", description = "A connector with this name already exists")
    @ApiResponse(responseCode = "422", description = "Invalid mTLS client certificate or key (API_CONNECTOR_MTLS_INVALID), "
            + "or an AI configuration that is not one of this organization (ILLEGAL_AI_CONFIG_BINDING)")
    ApiConnectorResponse create(@Valid @RequestBody CreateApiConnectorRequest body,
                                Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.create(body.toCommand(caller.organizationId()));
        auditWriter.record(AuditAction.API_CONNECTOR_CREATED, AuditResourceType.API_CONNECTOR,
                view.id(), caller, metadata("name", view.name(), "protocol", view.protocol().name()),
                auditContext);
        return ApiConnectorResponse.from(view);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Update an API connector "
            + "(omit an OAuth2 secret field to leave the stored value unchanged; "
            + "changing OAuth2 config evicts any cached access token)")
    @ApiResponse(responseCode = "200", description = "Connector updated")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    @ApiResponse(responseCode = "409", description = "A connector with this name already exists")
    @ApiResponse(responseCode = "400", description = "Unreadable body, or an unknown field in pagination_defaults")
    @ApiResponse(responseCode = "422", description = "Invalid mTLS client certificate or key "
            + "(API_CONNECTOR_MTLS_INVALID) or pagination default (API_PAGINATION_CONFIG_INVALID), "
            + "or a new AI configuration that is not one of this organization (ILLEGAL_AI_CONFIG_BINDING)")
    ApiConnectorResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateApiConnectorRequest body,
                                Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.update(id, caller.organizationId(), body.toCommand());
        var metadata = metadata("name", view.name());
        if (body.paginationDefaults() != null) {
            metadata.put("pagination_defaults", view.paginationDefaults() == null
                    ? "cleared" : view.paginationDefaults().strategy().name());
        }
        auditWriter.record(AuditAction.API_CONNECTOR_UPDATED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata, auditContext);
        return ApiConnectorResponse.from(view);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Delete an API connector")
    @ApiResponse(responseCode = "204", description = "Connector deleted")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    void delete(@PathVariable UUID id, Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        service.delete(id, caller.organizationId());
        auditWriter.record(AuditAction.API_CONNECTOR_DELETED, AuditResourceType.API_CONNECTOR,
                id, caller, new HashMap<>(), auditContext);
    }

    @PostMapping("/{id}/rotate-credentials")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Rotate a connector's secrets (#1019)",
            description = "Replaces only the supplied secret fields (blank or omitted fields are left "
                    + "unchanged), stamps credentials_rotated_at, re-arms the stale-secret warning and "
                    + "drops the cached OAuth2 token and mTLS context. Secrets are write-only.")
    @ApiResponse(responseCode = "200", description = "Credentials rotated; the updated connector")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    @ApiResponse(responseCode = "422", description = "No secret field supplied (API_CONNECTOR_ROTATION_EMPTY) "
            + "or invalid mTLS client certificate or key (API_CONNECTOR_MTLS_INVALID)")
    ApiConnectorResponse rotateCredentials(@PathVariable UUID id,
                                           @Valid @RequestBody RotateApiConnectorCredentialsRequest body,
                                           Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var result = service.rotateCredentials(id, caller.organizationId(), body.toCommand());
        var auditMetadata = metadata("name", result.connector().name());
        auditMetadata.put("rotated_fields", result.rotatedFields());
        auditWriter.record(AuditAction.API_CONNECTOR_CREDENTIALS_ROTATED, AuditResourceType.API_CONNECTOR,
                id, caller, auditMetadata, auditContext);
        return ApiConnectorResponse.from(result.connector());
    }

    @PostMapping("/{id}/test")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Probe connectivity to the connector's base URL "
            + "(for OAUTH2_CLIENT_CREDENTIALS connectors this also exercises the token fetch)")
    @ApiResponse(responseCode = "200", description = "Probe result")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    ApiConnectionTestResponse test(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiConnectionTestResponse.from(service.test(id, caller.organizationId()));
    }

    @GetMapping("/{id}/health")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Scheduled health of a connector: status, failure streak and the 20 newest probes")
    @ApiResponse(responseCode = "200", description = "Connector health")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    ApiConnectorHealthResponse health(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiConnectorHealthResponse.from(healthService.health(id, caller.organizationId()));
    }

    @GetMapping("/{id}/permissions")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "List per-user permissions on a connector")
    @ApiResponse(responseCode = "200", description = "Permission list")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    List<ApiConnectorPermissionResponse> listPermissions(@PathVariable UUID id,
                                                         Authentication authentication) {
        var caller = claims(authentication);
        return service.listPermissions(id, caller.organizationId()).stream()
                .map(ApiConnectorPermissionResponse::from)
                .toList();
    }

    @PostMapping("/{id}/permissions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Grant or update a user's access to a connector")
    @ApiResponse(responseCode = "201", description = "Permission granted")
    @ApiResponse(responseCode = "404", description = "Connector or user not found")
    ApiConnectorPermissionResponse grant(@PathVariable UUID id,
                                         @Valid @RequestBody GrantApiConnectorPermissionRequest body,
                                         Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.grantPermission(id, caller.organizationId(), caller.userId(), body.toCommand());
        auditWriter.record(AuditAction.API_PERMISSION_GRANTED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("user_id", body.userId().toString()), auditContext);
        return ApiConnectorPermissionResponse.from(view);
    }

    @PutMapping("/{id}/permissions/{permissionId}")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Update a user's access to a connector")
    @ApiResponse(responseCode = "200", description = "Permission updated")
    @ApiResponse(responseCode = "404", description = "Connector or permission not found")
    ApiConnectorPermissionResponse update(@PathVariable UUID id, @PathVariable UUID permissionId,
                                          @Valid @RequestBody UpdateApiConnectorPermissionRequest body,
                                          Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.updatePermission(id, caller.organizationId(), permissionId, body.toCommand());
        auditWriter.record(AuditAction.API_PERMISSION_UPDATED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("permission_id", permissionId.toString()), auditContext);
        return ApiConnectorPermissionResponse.from(view);
    }

    @DeleteMapping("/{id}/permissions/{permissionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Revoke a user's access to a connector")
    @ApiResponse(responseCode = "204", description = "Permission revoked")
    @ApiResponse(responseCode = "404", description = "Connector or permission not found")
    void revoke(@PathVariable UUID id, @PathVariable UUID permissionId, Authentication authentication,
                RequestAuditContext auditContext) {
        var caller = claims(authentication);
        service.revokePermission(id, caller.organizationId(), permissionId);
        auditWriter.record(AuditAction.API_PERMISSION_REVOKED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("permission_id", permissionId.toString()), auditContext);
    }

    @GetMapping("/{id}/permissions/groups")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "List per-group permissions on a connector")
    @ApiResponse(responseCode = "200", description = "Group permission list")
    @ApiResponse(responseCode = "404", description = "Connector not found")
    List<ApiConnectorGroupPermissionResponse> listGroupPermissions(@PathVariable UUID id,
                                                                   Authentication authentication) {
        var caller = claims(authentication);
        return service.listGroupPermissions(id, caller.organizationId()).stream()
                .map(ApiConnectorGroupPermissionResponse::from)
                .toList();
    }

    @PostMapping("/{id}/permissions/groups")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Grant or update a user group's access to a connector")
    @ApiResponse(responseCode = "201", description = "Group permission granted")
    @ApiResponse(responseCode = "404", description = "Connector or group not found")
    ApiConnectorGroupPermissionResponse grantGroup(
            @PathVariable UUID id,
            @Valid @RequestBody GrantApiConnectorGroupPermissionRequest body,
            Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.grantGroupPermission(id, caller.organizationId(), caller.userId(),
                body.toCommand());
        auditWriter.record(AuditAction.API_PERMISSION_GROUP_GRANTED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("group_id", body.groupId().toString()), auditContext);
        return ApiConnectorGroupPermissionResponse.from(view);
    }

    @PutMapping("/{id}/permissions/groups/{permissionId}")
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Update a user group's access to a connector")
    @ApiResponse(responseCode = "200", description = "Group permission updated")
    @ApiResponse(responseCode = "404", description = "Connector or permission not found")
    ApiConnectorGroupPermissionResponse updateGroup(
            @PathVariable UUID id, @PathVariable UUID permissionId,
            @Valid @RequestBody UpdateApiConnectorGroupPermissionRequest body,
            Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var view = service.updateGroupPermission(id, caller.organizationId(), permissionId, body.toCommand());
        auditWriter.record(AuditAction.API_PERMISSION_GROUP_UPDATED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("permission_id", permissionId.toString()), auditContext);
        return ApiConnectorGroupPermissionResponse.from(view);
    }

    @DeleteMapping("/{id}/permissions/groups/{permissionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
    @Operation(summary = "Revoke a user group's access to a connector")
    @ApiResponse(responseCode = "204", description = "Group permission revoked")
    @ApiResponse(responseCode = "404", description = "Connector or permission not found")
    void revokeGroup(@PathVariable UUID id, @PathVariable UUID permissionId,
                     Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        service.revokeGroupPermission(id, caller.organizationId(), permissionId);
        auditWriter.record(AuditAction.API_PERMISSION_GROUP_REVOKED, AuditResourceType.API_CONNECTOR,
                id, caller, metadata("permission_id", permissionId.toString()), auditContext);
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private static boolean isAdmin(JwtClaims caller) {
        return caller.has(Permission.QUERY_ADMIN);
    }

    /**
     * A body Jackson cannot bind, such as an unknown enum value. The global handler answers it 400
     * as well, in general words; this one names the connector.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, messageSource.getMessage(
                "error.api_connector_body_unreadable", null, LocaleContextHolder.getLocale()));
        problem.setProperty("error", "VALIDATION_ERROR");
        problem.setProperty("timestamp", Instant.now().toString());
        return problem;
    }

    private static java.util.Map<String, Object> metadata(String... kv) {
        var map = new HashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(kv[i], kv[i + 1]);
        }
        return map;
    }
}
