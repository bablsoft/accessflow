package com.bablsoft.accessflow.requestgroups.internal.web;

import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFinding;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingRenderer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import java.util.function.Function;

@RestController
@RequestMapping("/api/v1/request-groups")
@Tag(name = "Request Groups", description = "Bundle ordered query/API members into one reviewed group")
@RequiredArgsConstructor
class RequestGroupController {

    private final RequestGroupService requestGroupService;
    private final SqlReviewFindingRenderer sqlReviewFindingRenderer;
    private final OnBehalfOfPrincipalService onBehalfOfPrincipalService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a DRAFT request group with ordered members")
    @ApiResponse(responseCode = "201", description = "Draft created")
    @ApiResponse(responseCode = "403", description = "No permission on a member target")
    RequestGroupResponse create(@Valid @RequestBody CreateRequestGroupRequest body,
                                Authentication authentication) {
        var caller = claims(authentication);
        return RequestGroupResponse.from(requestGroupService.createDraft(
                body.toCommand(caller.organizationId(), caller.userId(), isAdmin(caller),
                        onBehalfOfPrincipalService.current().orElse(null))), renderer());
    }

    @GetMapping
    @Operation(summary = "List request groups (admins see all; others see their own)")
    @ApiResponse(responseCode = "200", description = "Page of groups")
    RequestGroupPageResponse list(Authentication authentication, Pageable pageable,
                                  @RequestParam(required = false) RequestGroupStatus status,
                                  @RequestParam(name = "submitted_by", required = false) UUID submittedByParam) {
        var caller = claims(authentication);
        var submittedBy = isAdmin(caller) ? submittedByParam : caller.userId();
        var filter = new RequestGroupListFilter(caller.organizationId(), submittedBy, status);
        return RequestGroupPageResponse.from(requestGroupService.list(filter,
                SpringPageableAdapter.toPageRequest(pageable)), renderer());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a request group with its ordered members and review timeline",
            description = "Returns the group with every recorded review decision (reviewer name and "
                    + "the role held when deciding — the current role for an older decision) and, "
                    + "while PENDING_REVIEW, review_progress: the approvals "
                    + "granted and the approvers still awaited. Readable by the submitter, a "
                    + "QUERY_ADMIN holder, anyone who already decided on the group and, while it "
                    + "is pending review, its eligible reviewers.")
    @ApiResponse(responseCode = "200", description = "The group")
    @ApiResponse(responseCode = "403", description = "Caller may not read this group")
    @ApiResponse(responseCode = "404", description = "Not found")
    RequestGroupResponse get(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return RequestGroupResponse.from(requestGroupService.getDetail(id,
                new GroupReviewService.ReviewerContext(caller.userId(), caller.organizationId(),
                        caller.roleName(), caller.permissions()), isAdmin(caller)), renderer());
    }

    @PutMapping("/{id}")
    @Operation(summary = "Replace a DRAFT group's fields and members")
    @ApiResponse(responseCode = "200", description = "Updated")
    @ApiResponse(responseCode = "409", description = "Group is not a DRAFT")
    RequestGroupResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateRequestGroupRequest body,
                                Authentication authentication) {
        var caller = claims(authentication);
        return RequestGroupResponse.from(requestGroupService.updateDraft(
                body.toCommand(id, caller.organizationId(), caller.userId(), isAdmin(caller))), renderer());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a DRAFT request group")
    @ApiResponse(responseCode = "204", description = "Deleted")
    void delete(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        requestGroupService.deleteDraft(id, caller.organizationId(), caller.userId());
    }

    @PostMapping("/{id}/submit")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Submit a DRAFT group for AI + review (or break-glass force-approve)")
    @ApiResponse(responseCode = "202", description = "Accepted for governance")
    @ApiResponse(responseCode = "403", description = "Break-glass requires can_break_glass on every target")
    @ApiResponse(responseCode = "422", description = "A member changes rows that the target's data change ledger "
            + "cannot record, and the target refuses that (DATA_CHANGE_UNRECORDABLE)")
    RequestGroupResponse submit(@PathVariable UUID id, @Valid @RequestBody SubmitRequestGroupRequest body,
                                Authentication authentication, RequestAuditContext auditContext) {
        var caller = claims(authentication);
        requestGroupService.submit(new SubmitRequestGroupCommand(id, caller.organizationId(),
                caller.userId(), isAdmin(caller), body.breakGlass(), body.scheduledFor(),
                auditContext.ipAddress(), auditContext.userAgent(),
                onBehalfOfPrincipalService.current().orElse(null)));
        return RequestGroupResponse.from(requestGroupService.get(id, caller.organizationId(),
                caller.userId(), isAdmin(caller)), renderer());
    }

    @PostMapping("/{id}/execute")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Run an APPROVED group's members in order")
    @ApiResponse(responseCode = "202", description = "Executed")
    RequestGroupResponse execute(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        return RequestGroupResponse.from(requestGroupService.execute(id, caller.organizationId(),
                caller.userId(), isAdmin(caller)), renderer());
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a pending or scheduled-approved group (submitter only)")
    @ApiResponse(responseCode = "200", description = "Cancelled")
    RequestGroupResponse cancel(@PathVariable UUID id, Authentication authentication) {
        var caller = claims(authentication);
        requestGroupService.cancel(id, caller.organizationId(), caller.userId());
        return RequestGroupResponse.from(requestGroupService.get(id, caller.organizationId(),
                caller.userId(), isAdmin(caller)), renderer());
    }

    /** Findings are stored as rule id + args; the message is rendered in the caller's locale (#864). */
    private Function<SqlReviewFinding, String> renderer() {
        var locale = LocaleContextHolder.getLocale();
        return finding -> sqlReviewFindingRenderer.message(finding, locale);
    }

    private static JwtClaims claims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private static boolean isAdmin(JwtClaims caller) {
        return caller.has(Permission.QUERY_ADMIN);
    }
}
