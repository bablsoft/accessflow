package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateFilter;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionService;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateView;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Saved API calls (#978). Loading one submits nothing; the call still goes through /api-requests. */
@RestController
@RequestMapping("/api/v1/api-call-templates")
@Tag(name = "API Call Templates", description = "Saved API calls a user can load into the API editor")
@RequiredArgsConstructor
class ApiCallTemplateController {

    // Every row carries its request body, so an unbounded page could be very large.
    private static final int MAX_PAGE_SIZE = 100;

    private final ApiCallTemplateService templateService;
    private final ApiCallTemplateVersionService versionService;
    private final ApiGovAuditWriter auditWriter;
    private final MessageSource messageSource;

    @GetMapping
    @Operation(summary = "List the API call templates the caller may read",
            description = "The caller's own templates plus every TEAM template in the organization, most "
                    + "recently updated first. The sort parameter is ignored.")
    @ApiResponse(responseCode = "200", description = "Page of templates")
    @ApiResponse(responseCode = "400", description = "A filter value cannot be read")
    ApiCallTemplatePageResponse list(
            @Parameter(description = "Case-insensitive text in the name or description")
            @RequestParam(required = false) String q,
            @Parameter(description = "Only PRIVATE or only TEAM templates")
            @RequestParam(required = false) ApiCallTemplateVisibility visibility,
            @Parameter(description = "Only templates pinned to this connector")
            @RequestParam(name = "connector_id", required = false) UUID connectorId,
            @Parameter(description = "Only templates with this exact, case-sensitive tag")
            @RequestParam(required = false) String tag,
            Authentication authentication, Pageable pageable) {
        var caller = claims(authentication);
        return ApiCallTemplatePageResponse.from(
                templateService.list(caller.organizationId(), caller.userId(),
                        new ApiCallTemplateFilter(connectorId, tag, visibility, q), bounded(pageable)),
                caller.userId());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PERM_QUERY_SUBMIT_DML')")
    @Operation(summary = "Create an API call template owned by the caller")
    @ApiResponse(responseCode = "201", description = "Template created")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "403", description = "Caller lacks QUERY_SUBMIT_DML")
    @ApiResponse(responseCode = "404", description = "Connector not found in this organization")
    @ApiResponse(responseCode = "409", description = "Caller already owns a template with this name")
    @ApiResponse(responseCode = "422", description = "Operation not in the catalog, or invalid body content")
    ResponseEntity<ApiCallTemplateResponse> create(@Valid @RequestBody CreateApiCallTemplateRequest body,
                                                   Authentication authentication,
                                                   RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var created = templateService.create(body.toCommand(caller.organizationId(), caller.userId()));
        audit(AuditAction.API_CALL_TEMPLATE_CREATED, created, metadata(created), caller, auditContext);
        var location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location)
                .body(ApiCallTemplateResponse.from(created, caller.userId()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an API call template")
    @ApiResponse(responseCode = "200", description = "Template")
    @ApiResponse(responseCode = "404", description = "Template not found or not visible to the caller")
    ApiCallTemplateResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiCallTemplateResponse.from(
                templateService.get(id, caller.organizationId(), caller.userId()), caller.userId());
    }

    @PutMapping("/{id}")
    @Operation(summary = "Replace an API call template (owner only)",
            description = "An omitted optional field is cleared. Identical content records no new version.")
    @ApiResponse(responseCode = "200", description = "Template updated")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "403", description = "Caller can read the template but does not own it")
    @ApiResponse(responseCode = "404", description = "Template not visible, or connector not found")
    @ApiResponse(responseCode = "409", description = "Owner already has another template with this name")
    @ApiResponse(responseCode = "422", description = "Operation not in the catalog, or invalid body content")
    ApiCallTemplateResponse update(@PathVariable UUID id,
                                   @Valid @RequestBody UpdateApiCallTemplateRequest body,
                                   Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var updated = templateService.update(id, caller.organizationId(), caller.userId(), body.toCommand());
        audit(AuditAction.API_CALL_TEMPLATE_UPDATED, updated, metadata(updated), caller, auditContext);
        return ApiCallTemplateResponse.from(updated, caller.userId());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete an API call template and its history (owner only)")
    @ApiResponse(responseCode = "204", description = "Template deleted")
    @ApiResponse(responseCode = "403", description = "Caller can read the template but does not own it")
    @ApiResponse(responseCode = "404", description = "Template not found or not visible to the caller")
    void delete(@PathVariable UUID id, Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var deleted = templateService.delete(id, caller.organizationId(), caller.userId());
        audit(AuditAction.API_CALL_TEMPLATE_DELETED, deleted, metadata(deleted), caller, auditContext);
    }

    @GetMapping("/{id}/versions")
    @Operation(summary = "List the version history of an API call template, newest first")
    @ApiResponse(responseCode = "200", description = "Page of version snapshots")
    @ApiResponse(responseCode = "404", description = "Template not found or not visible to the caller")
    ApiCallTemplateVersionPageResponse listVersions(@PathVariable UUID id, Authentication authentication,
                                                    Pageable pageable) {
        var caller = claims(authentication);
        return ApiCallTemplateVersionPageResponse.from(versionService.listVersions(id,
                caller.organizationId(), caller.userId(), bounded(pageable)));
    }

    @GetMapping("/{id}/versions/{versionId}")
    @Operation(summary = "Get one version snapshot of an API call template")
    @ApiResponse(responseCode = "200", description = "Version snapshot")
    @ApiResponse(responseCode = "404", description = "Template not visible, or no such version")
    ApiCallTemplateVersionResponse getVersion(@PathVariable UUID id, @PathVariable UUID versionId,
                                              Authentication authentication) {
        var caller = claims(authentication);
        return ApiCallTemplateVersionResponse.from(versionService.getVersion(id, versionId,
                caller.organizationId(), caller.userId()));
    }

    @PostMapping("/{id}/versions/{versionId}/restore")
    @Operation(summary = "Restore an API call template to an earlier version (owner only)",
            description = "Records a new RESTORED version; no history is removed.")
    @ApiResponse(responseCode = "200", description = "Template restored")
    @ApiResponse(responseCode = "403", description = "Caller can read the template but does not own it")
    @ApiResponse(responseCode = "404", description = "Template not visible, or no such version")
    @ApiResponse(responseCode = "409", description = "Owner already has another template with the restored name")
    ApiCallTemplateResponse restoreVersion(@PathVariable UUID id, @PathVariable UUID versionId,
                                           Authentication authentication,
                                           RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var restored = templateService.restoreVersion(id, versionId, caller.organizationId(),
                caller.userId());
        var metadata = metadata(restored);
        metadata.put("restored_version_id", versionId.toString());
        audit(AuditAction.API_CALL_TEMPLATE_RESTORED, restored, metadata, caller, auditContext);
        return ApiCallTemplateResponse.from(restored, caller.userId());
    }

    /**
     * A body Jackson cannot bind, such as an unknown {@code visibility} or a non-UUID
     * {@code connector_id}, is a client error. Nothing maps the parse failure globally, so without
     * this the security module's catch-all turns it into a 500.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                messageSource.getMessage("error.api_call_template_body_unreadable", null,
                        LocaleContextHolder.getLocale()));
        problem.setProperty("error", "VALIDATION_ERROR");
        problem.setProperty("timestamp", Instant.now().toString());
        return problem;
    }

    private void audit(AuditAction action, ApiCallTemplateView template, Map<String, Object> metadata,
                       JwtClaims caller, RequestAuditContext auditContext) {
        auditWriter.record(action, AuditResourceType.API_CALL_TEMPLATE, template.id(), caller, metadata,
                auditContext);
    }

    private static Map<String, Object> metadata(ApiCallTemplateView view) {
        var map = new HashMap<String, Object>();
        map.put("visibility", view.visibility().name());
        map.put("version_number", view.versionNumber());
        if (view.connectorId() != null) {
            map.put("connector_id", view.connectorId().toString());
        }
        return map;
    }

    private static PageRequest bounded(Pageable pageable) {
        var request = SpringPageableAdapter.toPageRequest(pageable);
        return PageRequest.of(request.page(), Math.min(request.size(), MAX_PAGE_SIZE));
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }
}
