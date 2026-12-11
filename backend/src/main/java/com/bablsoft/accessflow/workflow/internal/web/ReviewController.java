package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.api.StepUpRequiredException;
import com.bablsoft.accessflow.security.api.StepUpService;
import com.bablsoft.accessflow.workflow.api.BulkReviewCommentRequiredException;
import com.bablsoft.accessflow.workflow.api.ReviewService;
import com.bablsoft.accessflow.workflow.api.ReviewService.DecisionOutcome;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewerContext;
import com.bablsoft.accessflow.workflow.api.ReviewService.RowStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/reviews")
@Tag(name = "Reviews", description = "Reviewer workflow endpoints")
@RequiredArgsConstructor
class ReviewController {

    private final ReviewService reviewService;
    private final ReviewDecisionAuditWriter auditWriter;
    private final StepUpService stepUpService;

    @GetMapping("/pending")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "List queries the caller can act on as a reviewer",
            description = "Each row carries `review_progress` — approvals granted against the "
                    + "required minimum at the current stage, and who approved — when the "
                    + "datasource's review plan has approver rules.")
    @ApiResponse(responseCode = "200", description = "Page of currently-actionable pending queries")
    @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    @ApiResponse(responseCode = "403", description = "Caller is not a reviewer")
    PendingReviewsPageResponse listPending(Authentication authentication, Pageable pageable) {
        var caller = currentClaims(authentication);
        var page = reviewService.listPendingForReviewer(toContext(caller),
                        SpringPageableAdapter.toPageRequest(pageable))
                .map(PendingReviewItem::from);
        return PendingReviewsPageResponse.from(page);
    }

    @PostMapping("/{queryId}/approve")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Record an approval for a query awaiting review")
    @ApiResponse(responseCode = "200", description = "Decision recorded; resulting status returned")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    @ApiResponse(responseCode = "403", description = "Caller is the submitter, not a reviewer, or not an eligible approver")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is not in PENDING_REVIEW")
    ReviewDecisionResponse approve(@PathVariable UUID queryId,
                                   @Valid @RequestBody ReviewDecisionRequest body,
                                   Authentication authentication,
                                   RequestAuditContext auditContext) {
        var caller = currentClaims(authentication);
        var outcome = reviewService.approve(queryId, toContext(caller), body.comment());
        auditWriter.record(AuditAction.QUERY_APPROVED, queryId, caller, outcome, body.comment(),
                auditContext);
        return ReviewDecisionResponse.from(queryId, outcome);
    }

    @PostMapping("/{queryId}/reject")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Reject a query awaiting review")
    @ApiResponse(responseCode = "200", description = "Decision recorded; query transitioned to REJECTED")
    @ApiResponse(responseCode = "400", description = "Validation error (comment is required)")
    @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    @ApiResponse(responseCode = "403", description = "Caller is the submitter, not a reviewer, or not an eligible approver")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is not in PENDING_REVIEW")
    ReviewDecisionResponse reject(@PathVariable UUID queryId,
                                  @Valid @RequestBody ReviewRejectRequest body,
                                  Authentication authentication,
                                  RequestAuditContext auditContext) {
        var caller = currentClaims(authentication);
        var outcome = reviewService.reject(queryId, toContext(caller), body.comment());
        auditWriter.record(AuditAction.QUERY_REJECTED, queryId, caller, outcome, body.comment(),
                auditContext);
        return ReviewDecisionResponse.from(queryId, outcome);
    }

    @PostMapping("/{queryId}/decide")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Commit an approve/reject from a one-tap push action, gated by step-up auth",
            description = "AF-444. Requires a single-use step-up token from POST /auth/step-up bound to "
                    + "the caller. The self-approval and reviewer-eligibility guards still apply — a user "
                    + "can never approve their own query from any channel.")
    @ApiResponse(responseCode = "200", description = "Decision recorded; resulting status returned")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "401", description = "Missing/invalid JWT, or missing/expired step-up token")
    @ApiResponse(responseCode = "403", description = "Caller is the submitter, not a reviewer, or not an eligible approver")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is not in PENDING_REVIEW")
    ReviewDecisionResponse decide(@PathVariable UUID queryId,
                                  @Valid @RequestBody PushDecisionRequest body,
                                  Authentication authentication,
                                  RequestAuditContext auditContext) {
        var caller = currentClaims(authentication);
        var stepUpUserId = stepUpService.consume(body.stepUpToken());
        if (!stepUpUserId.equals(caller.userId())) {
            throw new StepUpRequiredException();
        }
        boolean reject = body.decision() == PushDecisionRequest.PushDecisionType.REJECT;
        DecisionOutcome outcome = reject
                ? reviewService.reject(queryId, toContext(caller), body.comment())
                : reviewService.approve(queryId, toContext(caller), body.comment());
        var auditAction = reject ? AuditAction.QUERY_REJECTED : AuditAction.QUERY_APPROVED;
        auditWriter.record(auditAction, queryId, caller, outcome, body.comment(), auditContext,
                Map.of("channel", "PUSH", "step_up", true));
        return ReviewDecisionResponse.from(queryId, outcome);
    }

    @PostMapping("/{queryId}/request-changes")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Request changes from the submitter; query stays PENDING_REVIEW")
    @ApiResponse(responseCode = "200", description = "Decision recorded; status unchanged")
    @ApiResponse(responseCode = "400", description = "Validation error (comment is required)")
    @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    @ApiResponse(responseCode = "403", description = "Caller is the submitter, not a reviewer, or not an eligible approver")
    @ApiResponse(responseCode = "404", description = "Query not found")
    @ApiResponse(responseCode = "409", description = "Query is not in PENDING_REVIEW")
    ReviewDecisionResponse requestChanges(@PathVariable UUID queryId,
                                          @Valid @RequestBody ReviewChangeRequestRequest body,
                                          Authentication authentication) {
        var caller = currentClaims(authentication);
        var outcome = reviewService.requestChanges(queryId, toContext(caller), body.comment());
        return ReviewDecisionResponse.from(queryId, outcome);
    }

    @PostMapping("/bulk")
    @PreAuthorize("hasAuthority('PERM_QUERY_REVIEW')")
    @Operation(summary = "Apply the same decision to a batch of queries; per-row outcomes")
    @ApiResponse(responseCode = "200",
            description = "Per-row results; partial failures do not roll back successful rows")
    @ApiResponse(responseCode = "400", description = "Validation error (empty list, oversized list, or missing required comment)")
    @ApiResponse(responseCode = "401", description = "Missing or invalid JWT")
    @ApiResponse(responseCode = "403", description = "Caller is not a reviewer")
    BulkReviewDecisionResponse bulkDecide(@Valid @RequestBody BulkReviewDecisionRequest body,
                                          Authentication authentication,
                                          RequestAuditContext auditContext) {
        if (body.requiresComment() && (body.comment() == null || body.comment().isBlank())) {
            throw new BulkReviewCommentRequiredException(body.decision());
        }
        var caller = currentClaims(authentication);
        var outcome = reviewService.bulkDecide(body.queryIds(), body.decision(),
                toContext(caller), body.comment());
        var auditAction = body.decision() == DecisionType.REJECTED
                ? AuditAction.QUERY_REJECTED
                : AuditAction.QUERY_APPROVED;
        // REQUESTED_CHANGES is not transitional and has no audit action of its own today;
        // skip auditing those rows (parity with the single-row /request-changes endpoint).
        boolean shouldAudit = body.decision() != DecisionType.REQUESTED_CHANGES;
        if (shouldAudit) {
            for (var row : outcome.rows()) {
                if (row.status() == RowStatus.SUCCESS) {
                    auditWriter.record(auditAction, row.queryRequestId(), caller, row.outcome(),
                            body.comment(), auditContext);
                }
            }
        }
        return BulkReviewDecisionResponse.from(outcome);
    }

    private static JwtClaims currentClaims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }

    private static ReviewerContext toContext(JwtClaims caller) {
        return new ReviewerContext(caller.userId(), caller.organizationId(), caller.roleName(),
                caller.permissions());
    }
}
