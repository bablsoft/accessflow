package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyService;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyView;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Admin management of the ordered rules that route a governed API call after AI analysis (#1330).
 * Policies are returned in the order the engine evaluates them.
 */
@RestController
@RequestMapping("/api/v1/admin/api-routing-policies")
@Tag(name = "API Routing Policies",
        description = "Auto-approve, auto-reject or escalate governed API calls (#1330)")
@PreAuthorize("hasAuthority('PERM_API_CONNECTOR_MANAGE')")
@RequiredArgsConstructor
class AdminApiRoutingPolicyController {

    private final ApiRoutingPolicyService routingPolicyService;
    private final ApiGovAuditWriter auditWriter;
    private final MessageSource messageSource;

    @GetMapping
    @Operation(summary = "List API routing policies in evaluation order",
            description = "With connector_id: that connector's policies plus the organization-wide ones.")
    @ApiResponse(responseCode = "200", description = "Routing policies, in evaluation order")
    @ApiResponse(responseCode = "404", description = "Connector not found in this organization")
    List<ApiRoutingPolicyResponse> list(@RequestParam(name = "connector_id", required = false) UUID connectorId,
                                        Authentication authentication) {
        var caller = claims(authentication);
        return routingPolicyService.list(caller.organizationId(), connectorId).stream()
                .map(ApiRoutingPolicyResponse::from)
                .toList();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get an API routing policy")
    @ApiResponse(responseCode = "200", description = "Routing policy")
    @ApiResponse(responseCode = "404", description = "Routing policy not found")
    ApiRoutingPolicyResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return ApiRoutingPolicyResponse.from(routingPolicyService.get(id, caller.organizationId()));
    }

    @PostMapping
    @Operation(summary = "Create an API routing policy")
    @ApiResponse(responseCode = "201", description = "Routing policy created")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "404", description = "Connector not found in this organization")
    @ApiResponse(responseCode = "422", description = "Approval count contradicts the action, or unknown HTTP verb")
    ResponseEntity<ApiRoutingPolicyResponse> create(@Valid @RequestBody CreateApiRoutingPolicyRequest body,
                                                    Authentication authentication,
                                                    RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var created = routingPolicyService.create(caller.organizationId(), body.toCommand());
        auditWriter.record(AuditAction.API_ROUTING_POLICY_CREATED, AuditResourceType.API_ROUTING_POLICY,
                created.id(), caller, metadata(created), auditContext);
        var location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(ApiRoutingPolicyResponse.from(created));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Replace an API routing policy")
    @ApiResponse(responseCode = "200", description = "Routing policy updated")
    @ApiResponse(responseCode = "400", description = "Request body failed validation")
    @ApiResponse(responseCode = "404", description = "Routing policy or connector not found")
    @ApiResponse(responseCode = "409", description = "The policy changed since it was read")
    @ApiResponse(responseCode = "422", description = "Approval count contradicts the action, or unknown HTTP verb")
    ApiRoutingPolicyResponse update(@PathVariable UUID id,
                                    @Valid @RequestBody UpdateApiRoutingPolicyRequest body,
                                    Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var updated = routingPolicyService.update(id, caller.organizationId(), body.toCommand());
        auditWriter.record(AuditAction.API_ROUTING_POLICY_UPDATED, AuditResourceType.API_ROUTING_POLICY,
                id, caller, metadata(updated), auditContext);
        return ApiRoutingPolicyResponse.from(updated);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete an API routing policy")
    @ApiResponse(responseCode = "204", description = "Routing policy deleted")
    @ApiResponse(responseCode = "404", description = "Routing policy not found")
    void delete(@PathVariable UUID id, Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var deleted = routingPolicyService.delete(id, caller.organizationId());
        auditWriter.record(AuditAction.API_ROUTING_POLICY_DELETED, AuditResourceType.API_ROUTING_POLICY,
                id, caller, metadata(deleted), auditContext);
    }

    /**
     * A body Jackson cannot bind — an unknown {@code action} or {@code min_risk_level}, a non-UUID
     * {@code connector_id} — is a client error. Nothing maps the parse failure globally, so without
     * this the security module's catch-all turns it into a 500.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex) {
        var detail = messageSource.getMessage("error.api_routing_policy_body_unreadable", null,
                LocaleContextHolder.getLocale());
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setProperty("error", "VALIDATION_ERROR");
        problem.setProperty("timestamp", Instant.now().toString());
        return problem;
    }

    private static Map<String, Object> metadata(ApiRoutingPolicyView view) {
        var map = new HashMap<String, Object>();
        map.put("name", view.name());
        map.put("action", view.action().name());
        map.put("priority", view.priority());
        map.put("enabled", view.enabled());
        if (view.connectorId() != null) {
            map.put("connector_id", view.connectorId().toString());
        }
        if (view.requiredApprovals() != null) {
            map.put("required_approvals", view.requiredApprovals());
        }
        return map;
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }
}
