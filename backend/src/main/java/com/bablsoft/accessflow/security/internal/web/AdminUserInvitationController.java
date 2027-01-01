package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.security.api.BulkInvitationAction;
import com.bablsoft.accessflow.security.api.BulkUserInvitationService;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import com.bablsoft.accessflow.security.internal.web.model.BulkInvitationActionRequest;
import com.bablsoft.accessflow.security.internal.web.model.BulkInvitationActionResponse;
import com.bablsoft.accessflow.security.internal.web.model.BulkInviteRequest;
import com.bablsoft.accessflow.security.internal.web.model.BulkInviteResponse;
import com.bablsoft.accessflow.security.internal.web.model.InviteUserRequest;
import com.bablsoft.accessflow.security.internal.web.model.UserInvitationPageResponse;
import com.bablsoft.accessflow.security.internal.web.model.UserInvitationResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/users/invitations")
@PreAuthorize("hasAuthority('PERM_USER_MANAGE')")
@Tag(name = "Admin User Invitations", description = "Invite users by email (ADMIN only)")
@RequiredArgsConstructor
@Slf4j
class AdminUserInvitationController {

    private final UserInvitationService invitationService;
    private final BulkUserInvitationService bulkInvitationService;
    private final AuditLogService auditLogService;

    @GetMapping
    @Operation(summary = "List user invitations for the caller's organization, "
            + "optionally filtered by status and by email")
    @ApiResponse(responseCode = "200", description = "Page of invitations")
    @ApiResponse(responseCode = "400", description = "q is longer than 255 characters, or an unknown status")
    UserInvitationPageResponse list(Authentication authentication,
                                    @Parameter(description = "Keep only invitations with this status; one past "
                                            + "its expiry is EXPIRED, not PENDING")
                                    @RequestParam(required = false) UserInvitationStatusType status,
                                    @Parameter(description = "Keep only invitations whose email contains this "
                                            + "text (case-insensitive)")
                                    @RequestParam(required = false)
                                    @Size(max = 255, message = "{validation.invite.search.max}") String q,
                                    Pageable pageable) {
        var caller = claims(authentication);
        var page = invitationService.list(caller.organizationId(), new UserInvitationFilter(status, q),
                SpringPageableAdapter.toPageRequest(pageable));
        return UserInvitationPageResponse.from(page);
    }

    @PostMapping
    @Operation(summary = "Invite a user to join the caller's organization",
            description = "Reissues the existing invitation when the one for this email has expired")
    @ApiResponse(responseCode = "201", description = "Invitation created and emailed")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "403", description = "Groups were sent without the GROUP_MANAGE permission")
    @ApiResponse(responseCode = "404", description = "Role or user group not found")
    @ApiResponse(responseCode = "409", description = "The email is already a member or has a pending invitation, "
            + "or the seat quota is used up")
    @ApiResponse(responseCode = "422", description = "System SMTP is not configured")
    ResponseEntity<UserInvitationResponse> invite(@Valid @RequestBody InviteUserRequest request,
                                                  Authentication authentication,
                                                  RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var issued = invitationService.invite(
                new InviteUserCommand(request.email(), request.displayName(), request.role(),
                        request.roleId(), request.groupIds(), caller.has(Permission.GROUP_MANAGE)),
                caller.organizationId(),
                caller.userId());
        recordAudit(AuditAction.USER_INVITED, issued.invitation().id(), caller, auditContext,
                invitedMetadata(issued.invitation()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(UserInvitationResponse.from(issued.invitation()));
    }

    @PostMapping("/bulk")
    @Operation(summary = "Invite up to 100 people, with an outcome per row",
            description = "Each row is handled on its own by the rules of a single invitation, so a row that "
                    + "fails does not affect the others")
    @ApiResponse(responseCode = "200", description = "One result per row, in request order")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "403", description = "Groups were sent without the GROUP_MANAGE permission")
    @ApiResponse(responseCode = "422", description = "System SMTP is not configured")
    BulkInviteResponse bulkInvite(@Valid @RequestBody BulkInviteRequest request, Authentication authentication,
                                  RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var results = bulkInvitationService.invite(request.toCommand(caller.has(Permission.GROUP_MANAGE)),
                caller.organizationId(), caller.userId(), LocaleContextHolder.getLocale(),
                invitation -> {
                    var metadata = new HashMap<>(invitedMetadata(invitation));
                    metadata.put("bulk", true);
                    recordAudit(AuditAction.USER_INVITED, invitation.id(), caller, auditContext, metadata);
                });
        return BulkInviteResponse.from(results);
    }

    @PostMapping("/bulk-action")
    @Operation(summary = "Resend or revoke up to 100 invitations, with an outcome per invitation")
    @ApiResponse(responseCode = "200", description = "One result per distinct id, in request order")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "422", description = "A resend while system SMTP is not configured")
    BulkInvitationActionResponse bulkAction(@Valid @RequestBody BulkInvitationActionRequest request,
                                            Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var auditAction = request.action() == BulkInvitationAction.RESEND
                ? AuditAction.USER_INVITATION_RESENT : AuditAction.USER_INVITATION_REVOKED;
        var results = bulkInvitationService.apply(request.invitationIds(), request.action(),
                caller.organizationId(), caller.userId(), LocaleContextHolder.getLocale(),
                id -> recordAudit(auditAction, id, caller, auditContext, Map.of("bulk", true)));
        return BulkInvitationActionResponse.from(results);
    }

    @PostMapping("/{id}/resend")
    @Operation(summary = "Reissue the token and resend the invitation email")
    @ApiResponse(responseCode = "200", description = "Invitation resent")
    @ApiResponse(responseCode = "404", description = "Invitation not found")
    @ApiResponse(responseCode = "422", description = "Invitation cannot be resent (accepted or revoked)")
    UserInvitationResponse resend(@PathVariable UUID id, Authentication authentication,
                                  RequestAuditContext auditContext) {
        var caller = claims(authentication);
        var issued = invitationService.resend(id, caller.organizationId(), caller.userId());
        recordAudit(AuditAction.USER_INVITATION_RESENT, id, caller, auditContext, Map.of());
        return UserInvitationResponse.from(issued.invitation());
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Revoke a pending invitation")
    @ApiResponse(responseCode = "204", description = "Invitation revoked")
    @ApiResponse(responseCode = "404", description = "Invitation not found")
    @ApiResponse(responseCode = "422", description = "Invitation already accepted")
    ResponseEntity<Void> revoke(@PathVariable UUID id, Authentication authentication,
                                RequestAuditContext auditContext) {
        var caller = claims(authentication);
        invitationService.revoke(id, caller.organizationId());
        recordAudit(AuditAction.USER_INVITATION_REVOKED, id, caller, auditContext, Map.of());
        return ResponseEntity.noContent().build();
    }

    private JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private static Map<String, Object> invitedMetadata(UserInvitationView invitation) {
        return Map.of("email", invitation.email(),
                "role", String.valueOf(invitation.roleName()),
                "group_ids", invitation.groupIds().stream().map(UUID::toString).toList());
    }

    private void recordAudit(AuditAction action, UUID resourceId, JwtClaims caller,
                             RequestAuditContext auditContext, Map<String, Object> metadata) {
        try {
            auditLogService.record(new AuditEntry(
                    action,
                    AuditResourceType.USER_INVITATION,
                    resourceId,
                    caller.organizationId(),
                    caller.userId(),
                    new HashMap<>(metadata),
                    auditContext.ipAddress(),
                    auditContext.userAgent()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for {} on invitation {}", action, resourceId, ex);
        }
    }
}
