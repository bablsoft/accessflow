package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.PrincipalType;
import com.bablsoft.accessflow.core.api.UpdateUserCommand;
import com.bablsoft.accessflow.core.api.UserAdminService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.web.model.AdminUserResponse;
import com.bablsoft.accessflow.security.internal.web.model.CreateUserRequest;
import com.bablsoft.accessflow.security.internal.web.model.UpdateUserRequest;
import com.bablsoft.accessflow.security.internal.web.model.UserAttributesResponse;
import com.bablsoft.accessflow.security.internal.web.model.UserOptionListResponse;
import com.bablsoft.accessflow.security.internal.web.model.UserOptionResponse;
import com.bablsoft.accessflow.security.internal.web.model.UserPageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasAuthority('PERM_USER_MANAGE')")
@Tag(name = "Admin Users", description = "User management endpoints (ADMIN only)")
@RequiredArgsConstructor
@Slf4j
class AdminUserController {

    private final UserAdminService userAdminService;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;

    @GetMapping
    @Operation(summary = "List users in the caller's organization (paginated), "
            + "optionally filtered by principal type and by email or display name")
    @ApiResponse(responseCode = "200", description = "Page of users")
    @ApiResponse(responseCode = "400", description = "q is longer than 100 characters, or an unknown principal type")
    @ApiResponse(responseCode = "403", description = "Caller is not an ADMIN")
    UserPageResponse listUsers(Authentication authentication,
                               @RequestParam(name = "principal_type", required = false)
                               PrincipalType principalType,
                               @Parameter(description = "Keep only users whose email or display name "
                                       + "contains this text (case-insensitive)")
                               @RequestParam(required = false)
                               @Size(max = 100, message = "{validation.search_query_size}") String q,
                               Pageable pageable) {
        var caller = currentClaims(authentication);
        var page = userAdminService.listUsers(caller.organizationId(), principalType, q,
                        SpringPageableAdapter.toPageRequest(pageable))
                .map(AdminUserResponse::from);
        return UserPageResponse.from(page);
    }

    // Each permission guards a write that takes a user id; its holder gets nothing else from this controller.
    @GetMapping("/options")
    @PreAuthorize("hasAnyAuthority('PERM_DATASOURCE_PERMISSION_MANAGE','PERM_MASKING_POLICY_MANAGE',"
            + "'PERM_ROW_SECURITY_MANAGE','PERM_ROW_LIMIT_POLICY_MANAGE','PERM_EXPORT_POLICY_MANAGE',"
            + "'PERM_DATA_BUDGET_MANAGE','PERM_API_CONNECTOR_MANAGE','PERM_DEPLOYMENT_PIPELINE_MANAGE',"
            + "'PERM_GROUP_MANAGE','PERM_SERVICE_ACCOUNT_MANAGE')")
    @Operation(summary = "List the active users for the settings screens that pick one")
    @ApiResponse(responseCode = "200",
            description = "Id, email, display name and principal type of each active user for the org")
    @ApiResponse(responseCode = "403", description = "Caller manages nothing that refers to a user")
    UserOptionListResponse options(Authentication authentication) {
        var caller = currentClaims(authentication);
        var users = userAdminService.listActiveOptions(caller.organizationId()).stream()
                .map(UserOptionResponse::from)
                .toList();
        return new UserOptionListResponse(users);
    }

    @PostMapping
    @Operation(summary = "Create a new local user in the caller's organization")
    @ApiResponse(responseCode = "201", description = "User created")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "409", description = "Email already exists")
    ResponseEntity<AdminUserResponse> createUser(@Valid @RequestBody CreateUserRequest request,
                                                 Authentication authentication,
                                                 RequestAuditContext auditContext) {
        var caller = currentClaims(authentication);
        var command = new CreateUserCommand(
                caller.organizationId(),
                request.email(),
                request.displayName(),
                passwordEncoder.encode(request.password()),
                request.role(),
                request.roleId(),
                false
        );
        var created = userAdminService.createHumanUser(command);
        recordAudit(AuditAction.USER_CREATED, created.id(), caller, auditContext,
                Map.of("email", created.email(), "role", String.valueOf(created.roleName())));
        var response = AdminUserResponse.from(created);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.id())
                .toUri();
        return ResponseEntity.created(location).body(response);
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update role, active flag, or display name for a user")
    @ApiResponse(responseCode = "200", description = "User updated")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "404", description = "User not found in caller's organization")
    @ApiResponse(responseCode = "409", description = "Target is a service account — use /admin/service-accounts/{id}")
    @ApiResponse(responseCode = "422", description = "Illegal user operation (e.g. self-demote)")
    AdminUserResponse updateUser(@PathVariable UUID id,
                                 @Valid @RequestBody UpdateUserRequest request,
                                 Authentication authentication) {
        var caller = currentClaims(authentication);
        var command = new UpdateUserCommand(request.role(), request.roleId(), request.active(),
                request.displayName(), request.attributes());
        var updated = userAdminService.updateHumanUser(id, caller.organizationId(),
                caller.userId(), command);
        return AdminUserResponse.from(updated);
    }

    @GetMapping("/{id}/attributes")
    @Operation(summary = "Get a user's admin-set attribute map (used by row-security predicates)")
    @ApiResponse(responseCode = "200", description = "User attribute map")
    @ApiResponse(responseCode = "404", description = "User not found in caller's organization")
    UserAttributesResponse getUserAttributes(@PathVariable UUID id, Authentication authentication) {
        var caller = currentClaims(authentication);
        return new UserAttributesResponse(
                userAdminService.getUserAttributes(id, caller.organizationId()));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Deactivate a user and revoke all of their refresh tokens")
    @ApiResponse(responseCode = "204", description = "User deactivated")
    @ApiResponse(responseCode = "404", description = "User not found in caller's organization")
    @ApiResponse(responseCode = "409", description = "Target is a service account — use /admin/service-accounts/{id}")
    @ApiResponse(responseCode = "422", description = "Cannot deactivate self")
    ResponseEntity<Void> deactivateUser(@PathVariable UUID id, Authentication authentication,
                                        RequestAuditContext auditContext) {
        var caller = currentClaims(authentication);
        // Refresh-token + JIT-grant revocation fan out from UserDeactivatedEvent listeners.
        userAdminService.deactivateHumanUser(id, caller.organizationId(), caller.userId());
        recordAudit(AuditAction.USER_DEACTIVATED, id, caller, auditContext, Map.of());

        return ResponseEntity.noContent().build();
    }

    private JwtClaims currentClaims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private void recordAudit(AuditAction action, UUID resourceId, JwtClaims caller,
                             RequestAuditContext auditContext, Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(
                    action,
                    AuditResourceType.USER,
                    resourceId,
                    caller.organizationId(),
                    caller.userId(),
                    new HashMap<>(metadata),
                    auditContext.ipAddress(),
                    auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for {} on user {}", action, resourceId, ex);
        }
    }
}
