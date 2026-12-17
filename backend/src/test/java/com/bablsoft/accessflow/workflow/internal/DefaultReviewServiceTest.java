package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.SystemRolePermissions;
import com.bablsoft.accessflow.core.api.ApprovalPredictionLookupService;
import com.bablsoft.accessflow.core.api.ApprovalPredictionSnapshot;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.IllegalQueryStatusTransitionException;
import com.bablsoft.accessflow.core.api.PendingReviewView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestNotFoundException;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RecordApprovalCommand;
import com.bablsoft.accessflow.core.api.RecordDecisionResult;
import com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingService;
import com.bablsoft.accessflow.workflow.api.QueryNotPendingReviewException;
import com.bablsoft.accessflow.workflow.api.ReviewService.ReviewerContext;
import com.bablsoft.accessflow.workflow.api.ReviewService.RowStatus;
import com.bablsoft.accessflow.workflow.api.ReviewerNotEligibleException;
import com.bablsoft.accessflow.workflow.internal.routing.RoutingDecisionService;
import com.bablsoft.accessflow.workflow.events.ReviewDecisionMadeEvent;
import com.bablsoft.accessflow.workflow.events.QueryApprovedEvent;
import com.bablsoft.accessflow.workflow.events.QueryRejectedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultReviewServiceTest {

    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @Mock QueryRequestStateService queryRequestStateService;
    @Mock com.bablsoft.accessflow.core.api.ReviewerEligibilityService reviewerEligibilityService;
    @Mock com.bablsoft.accessflow.core.api.ReviewDelegationLookupService reviewDelegationLookupService;
    @Mock com.bablsoft.accessflow.core.api.UserQueryService userQueryService;
    @Mock RoutingDecisionService routingDecisionService;
    @Mock ApprovalPredictionLookupService approvalPredictionLookupService;
    @Mock SqlReviewFindingService sqlReviewFindingService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MessageSource messageSource;
    @InjectMocks DefaultReviewService service;

    private final UUID queryId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();
    private final UUID otherOrgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // no shared stubs — keep tests explicit
    }

    @Test
    void approveTransitionsToApprovedWhenLastStageThresholdMet() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        assertThat(outcome.decision()).isEqualTo(DecisionType.APPROVED);
        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.APPROVED);
        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().stage()).isEqualTo(1);
        assertThat(captor.getValue().isLastStage()).isTrue();
        verify(eventPublisher).publishEvent(any(QueryApprovedEvent.class));
    }

    @Test
    void approveUsesRoutingOverrideForEffectiveMinApprovals() {
        // A single-stage plan needs 1 approval, but a routing policy escalated it to 2: the
        // effective minimum must flow into the approval command and gate stage advancement.
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(routingDecisionService.findEffectiveMinApprovals(queryId)).thenReturn(Optional.of(2));
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, false));

        service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().minApprovalsRequired()).isEqualTo(2);
        assertThat(captor.getValue().stage()).isEqualTo(1);
        assertThat(captor.getValue().isLastStage()).isTrue();
    }

    @Test
    void approveStaysPendingWhenStageThresholdNotMet() {
        givenPendingReview();
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, false));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), null);

        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(eventPublisher, never()).publishEvent(any(QueryApprovedEvent.class));
    }

    @Test
    void approveAdvancesToStage2AfterStage1Met() {
        givenPendingReview();
        givenTwoStagePlan();
        // stage-1 approver has approved; current stage should now be 2
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of(
                decisionAt(1, DecisionType.APPROVED, UUID.randomUUID())));
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED,
                        false));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.ADMIN), "fine");

        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.APPROVED);
        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().stage()).isEqualTo(2);
        assertThat(captor.getValue().isLastStage()).isTrue();
    }

    @Test
    void approveBlocksSubmitter() {
        givenPendingReviewSubmittedBy(reviewerId);

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                "ok"))
                .isInstanceOf(AccessDeniedException.class);

        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }

    /**
     * #874: a third party's decision on an agent-submitted request never carries the request's
     * principal — {@code review_decisions.on_behalf_of_user_id} is #622 provenance and confers
     * eligibility, so it stays NULL for every agent flow.
     */
    @Test
    void aThirdPartyDecisionOnAnAgentSubmissionRecordsNoOnBehalfOf() {
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(viewOnBehalfOf(submitterId, UUID.randomUUID())));
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().reviewerId()).isEqualTo(reviewerId);
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        assertThat(captor.getValue().delegationId()).isNull();
    }

    /**
     * #874: "Alice's agent submits, Alice approves" — the submitter is the agent, but the request
     * names Alice as the human it was submitted for, so the ban covers her too.
     */
    @Test
    void approveBlocksTheHumanTheSubmitterActedFor() {
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(viewOnBehalfOf(submitterId, reviewerId)));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                "ok"))
                .isInstanceOf(AccessDeniedException.class);

        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }

    @Test
    void rejectBlocksTheHumanTheSubmitterActedFor() {
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(viewOnBehalfOf(submitterId, reviewerId)));

        assertThatThrownBy(() -> service.reject(queryId, reviewerContext(UserRoleType.REVIEWER),
                "no"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void listPendingFiltersOutQueriesSubmittedOnBehalfOfTheCaller() {
        var view = viewOnBehalfOf(submitterId, reviewerId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void listPendingCarriesTheOnBehalfOfPrincipal() {
        var alice = UUID.randomUUID();
        var view = viewOnBehalfOf(submitterId, alice);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(null, "REVIEWER", 1)))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).singleElement()
                .extracting(pending -> pending.onBehalfOfUserId()).isEqualTo(alice);
    }

    @Test
    void approveBlocksAnalystEvenIfMatchedByUserId() {
        // The role gate runs before the plan lookup, so an ANALYST who appears as an
        // approver by user id never gets that far.
        givenPendingReview();

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.ANALYST),
                "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
    }

    @Test
    void approveBlocksReviewerNotMatchedAtCurrentStage() {
        givenPendingReview();
        // approver list maps a DIFFERENT user, no role match
        var someoneElse = UUID.randomUUID();
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(someoneElse, null, 1)))));
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                null))
                .isInstanceOf(ReviewerNotEligibleException.class);
    }

    @Test
    void approveBlocksCrossTenantReviewer() {
        givenPendingReview();
        // reviewer is in a different org
        var ctx = new ReviewerContext(reviewerId, otherOrgId, "REVIEWER",
                SystemRolePermissions.of(UserRoleType.REVIEWER));

        assertThatThrownBy(() -> service.approve(queryId, ctx, "ok"))
                .isInstanceOf(QueryRequestNotFoundException.class);
    }

    @Test
    void approveTranslatesIllegalTransitionToConflict() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenThrow(new IllegalQueryStatusTransitionException(queryId,
                        QueryStatus.APPROVED, QueryStatus.PENDING_REVIEW));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                "ok"))
                .isInstanceOf(QueryNotPendingReviewException.class);
    }

    @Test
    void approveOnNonPendingReviewQueryThrowsConflict() {
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(view(QueryStatus.APPROVED, submitterId)));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                "ok"))
                .isInstanceOf(QueryNotPendingReviewException.class);

        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }

    @Test
    void approveIdempotentReplayDoesNotPublishEvent() {
        givenPendingReview();
        givenSingleStagePlanWithMinApprovals(2);
        // A replay means a decision by THIS reviewer at this stage already exists — the previous
        // empty stub described a state a replay cannot occur in, and so never exercised the
        // one-authority-one-vote guard sitting in front of the replay path.
        when(queryRequestStateService.listDecisions(queryId))
                .thenReturn(List.of(decisionAt(1, DecisionType.APPROVED, reviewerId)));
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, true));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        assertThat(outcome.wasIdempotentReplay()).isTrue();
        verify(eventPublisher, never()).publishEvent(any(QueryApprovedEvent.class));
    }

    @Test
    void rejectTransitionsImmediately() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordRejection(eq(queryId), eq(reviewerId), eq(1), any(),
                any(), any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.REJECTED, false));

        var outcome = service.reject(queryId, reviewerContext(UserRoleType.REVIEWER),
                "needs more thought");

        assertThat(outcome.decision()).isEqualTo(DecisionType.REJECTED);
        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.REJECTED);
        verify(eventPublisher).publishEvent(any(QueryRejectedEvent.class));
    }

    @Test
    void rejectBlocksSubmitter() {
        givenPendingReviewSubmittedBy(reviewerId);

        assertThatThrownBy(() -> service.reject(queryId, reviewerContext(UserRoleType.REVIEWER),
                "no"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void requestChangesStaysPendingReview() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordChangesRequested(eq(queryId), eq(reviewerId), eq(1),
                any(), any(), any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, false));

        var outcome = service.requestChanges(queryId, reviewerContext(UserRoleType.REVIEWER),
                "please add WHERE");

        assertThat(outcome.decision()).isEqualTo(DecisionType.REQUESTED_CHANGES);
        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        verify(eventPublisher, never()).publishEvent(any(QueryApprovedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(QueryRejectedEvent.class));
    }

    @Test
    void listPendingReturnsEmptyForNonReviewerRole() {
        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.ANALYST),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
        verify(queryRequestLookupService, never()).findPendingForReviewer(any(), any(), any(),
                any(), anyBoolean(), any());
    }

    @Test
    void listPendingFiltersOutQueriesWhereCallerIsSubmitter() {
        var view = view(QueryStatus.PENDING_REVIEW, reviewerId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void listPendingIncludesActionableQueries() {
        var view = view(QueryStatus.PENDING_REVIEW, submitterId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(null, "REVIEWER", 1)))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().get(0).queryRequestId()).isEqualTo(queryId);
        assertThat(page.content().get(0).currentStage()).isEqualTo(1);
        assertThat(page.content().get(0).approvalProbability()).isNull();
    }

    /**
     * The advisory approval probability must cost exactly one lookup for the whole page — a per-row
     * call would be an N+1 on every queue render.
     */
    @Test
    void listPendingResolvesApprovalProbabilitiesInASingleBatchLookup() {
        var secondQueryId = UUID.randomUUID();
        var first = view(QueryStatus.PENDING_REVIEW, submitterId);
        var second = viewFor(secondQueryId, QueryStatus.PENDING_REVIEW, submitterId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(first, second), 0, 20, 2, 1));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(null, "REVIEWER", 1)))));
        // Second row is a skipped sentinel: no probability, so the queue shows nothing for it.
        when(approvalPredictionLookupService.findByQueryRequestIds(List.of(queryId, secondQueryId)))
                .thenReturn(List.of(
                        predictionSnapshot(queryId, 0.78, false, null),
                        predictionSnapshot(secondQueryId, null, true, "MODEL_NOT_SERVING")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).hasSize(2);
        assertThat(page.content().get(0).approvalProbability()).isEqualTo(0.78);
        assertThat(page.content().get(1).approvalProbability()).isNull();
        verify(approvalPredictionLookupService, times(1))
                .findByQueryRequestIds(List.of(queryId, secondQueryId));
    }

    @Test
    void listPendingResolvesSqlReviewBlockingCountsInASingleBatchLookup() {
        var secondQueryId = UUID.randomUUID();
        var first = view(QueryStatus.PENDING_REVIEW, submitterId);
        var second = viewFor(secondQueryId, QueryStatus.PENDING_REVIEW, submitterId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(first, second), 0, 20, 2, 1));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(null, "REVIEWER", 1)))));
        when(sqlReviewFindingService.countBlockingByQueryRequests(List.of(queryId, secondQueryId)))
                .thenReturn(Map.of(queryId, 2));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content().get(0).sqlReviewBlockingCount()).isEqualTo(2);
        assertThat(page.content().get(1).sqlReviewBlockingCount()).isZero();
        verify(sqlReviewFindingService, times(1))
                .countBlockingByQueryRequests(List.of(queryId, secondQueryId));
    }

    @Test
    void listPendingSkipsThePredictionLookupWhenNothingIsActionable() {
        var view = view(QueryStatus.PENDING_REVIEW, reviewerId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
        verifyNoInteractions(approvalPredictionLookupService);
    }

    private static ApprovalPredictionSnapshot predictionSnapshot(UUID queryRequestId,
                                                                 Double probability,
                                                                 boolean skipped,
                                                                 String skippedReason) {
        return new ApprovalPredictionSnapshot(UUID.randomUUID(), queryRequestId, probability, null,
                1, null, skipped, skippedReason, false, null,
                Instant.parse("2026-08-01T09:00:00Z"));
    }

    @Test
    void listPendingFiltersOutQueriesWhereCallerIsNotApproverAtCurrentStage() {
        var view = view(QueryStatus.PENDING_REVIEW, submitterId);
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));
        // Caller is approver only at stage 2; stage 1 still pending
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(UUID.randomUUID(), null, 1),
                        new ApproverRule(reviewerId, null, 2)))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void bulkDecideMapsExceptionsToPerRowStatuses() {
        // Stub MessageSource so the failure-row error messages resolve.
        when(messageSource.getMessage(any(String.class), eq(null), any())).thenReturn("err");

        var notFoundId = UUID.randomUUID();
        var selfApproveId = UUID.randomUUID();
        var wrongStateId = UUID.randomUUID();
        var successId = UUID.randomUUID();

        // NOT_FOUND
        when(queryRequestLookupService.findPendingReview(notFoundId)).thenReturn(Optional.empty());
        // FORBIDDEN — self approval
        when(queryRequestLookupService.findPendingReview(selfApproveId))
                .thenReturn(Optional.of(viewFor(selfApproveId, QueryStatus.PENDING_REVIEW, reviewerId)));
        // INVALID_STATE — query already approved
        when(queryRequestLookupService.findPendingReview(wrongStateId))
                .thenReturn(Optional.of(viewFor(wrongStateId, QueryStatus.APPROVED, submitterId)));
        // SUCCESS — happy path
        when(queryRequestLookupService.findPendingReview(successId))
                .thenReturn(Optional.of(viewFor(successId, QueryStatus.PENDING_REVIEW, submitterId)));
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(successId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        var outcome = service.bulkDecide(
                List.of(notFoundId, selfApproveId, wrongStateId, successId),
                DecisionType.APPROVED,
                reviewerContext(UserRoleType.REVIEWER),
                "ok");

        assertThat(outcome.rows()).hasSize(4);
        assertThat(outcome.rows().get(0).queryRequestId()).isEqualTo(notFoundId);
        assertThat(outcome.rows().get(0).status()).isEqualTo(RowStatus.NOT_FOUND);
        assertThat(outcome.rows().get(0).errorCode()).isEqualTo("QUERY_REQUEST_NOT_FOUND");
        assertThat(outcome.rows().get(1).status()).isEqualTo(RowStatus.FORBIDDEN);
        assertThat(outcome.rows().get(1).errorCode()).isEqualTo("FORBIDDEN");
        assertThat(outcome.rows().get(2).status()).isEqualTo(RowStatus.INVALID_STATE);
        assertThat(outcome.rows().get(2).errorCode()).isEqualTo("QUERY_NOT_PENDING_REVIEW");
        assertThat(outcome.rows().get(3).status()).isEqualTo(RowStatus.SUCCESS);
        assertThat(outcome.rows().get(3).outcome().decision()).isEqualTo(DecisionType.APPROVED);
        // Exactly one ReviewDecisionMadeEvent per SUCCESS — the failed rows must not publish.
        verify(eventPublisher).publishEvent(any(ReviewDecisionMadeEvent.class));
    }

    @Test
    void bulkDecideForbiddenWhenReviewerNotEligibleAtStage() {
        when(messageSource.getMessage(any(String.class), eq(null), any())).thenReturn("err");
        var id = UUID.randomUUID();
        when(queryRequestLookupService.findPendingReview(id))
                .thenReturn(Optional.of(viewFor(id, QueryStatus.PENDING_REVIEW, submitterId)));
        // Plan has a single approver who is not this reviewer.
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(UUID.randomUUID(), null, 1)))));
        when(queryRequestStateService.listDecisions(id)).thenReturn(List.of());

        var outcome = service.bulkDecide(List.of(id), DecisionType.REJECTED,
                reviewerContext(UserRoleType.REVIEWER), "no");

        assertThat(outcome.rows()).hasSize(1);
        assertThat(outcome.rows().get(0).status()).isEqualTo(RowStatus.FORBIDDEN);
        assertThat(outcome.rows().get(0).errorCode()).isEqualTo("REVIEWER_NOT_ELIGIBLE");
        verify(queryRequestStateService, never()).recordRejection(any(), any(), anyInt(), any(),
                any(), any());
    }

    @Test
    void bulkDecideRequestChangesRoutesThroughRequestChangesMethod() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordChangesRequested(eq(queryId), eq(reviewerId), eq(1),
                any(), any(), any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, false));

        var outcome = service.bulkDecide(List.of(queryId), DecisionType.REQUESTED_CHANGES,
                reviewerContext(UserRoleType.REVIEWER), "please narrow");

        assertThat(outcome.rows()).hasSize(1);
        assertThat(outcome.rows().get(0).status()).isEqualTo(RowStatus.SUCCESS);
        assertThat(outcome.rows().get(0).outcome().decision())
                .isEqualTo(DecisionType.REQUESTED_CHANGES);
        verify(queryRequestStateService).recordChangesRequested(eq(queryId), eq(reviewerId),
                eq(1), eq("please narrow"), eq(null), eq(null));
    }

    @Test
    void bulkDecideEmptyListReturnsEmptyOutcome() {
        var outcome = service.bulkDecide(List.of(), DecisionType.APPROVED,
                reviewerContext(UserRoleType.REVIEWER), null);

        assertThat(outcome.rows()).isEmpty();
        verify(queryRequestLookupService, never()).findPendingReview(any());
    }

    @Test
    void bulkDecideIdempotentReplayDoesNotPublishEvent() {
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, true));

        var outcome = service.bulkDecide(List.of(queryId), DecisionType.APPROVED,
                reviewerContext(UserRoleType.REVIEWER), "ok");

        assertThat(outcome.rows()).hasSize(1);
        assertThat(outcome.rows().get(0).status()).isEqualTo(RowStatus.SUCCESS);
        assertThat(outcome.rows().get(0).outcome().wasIdempotentReplay()).isTrue();
        verify(eventPublisher, never()).publishEvent(any(QueryApprovedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(ReviewDecisionMadeEvent.class));
    }

    private PendingReviewView viewFor(UUID id, QueryStatus status, UUID submittedBy) {
        return new PendingReviewView(
                id, datasourceId, "ds", organizationId, submittedBy, "submitter@example.com",
                "SELECT 1", QueryType.SELECT, status, "justification",
                UUID.randomUUID(), RiskLevel.LOW, 10, "summary",
                Instant.parse("2025-01-15T10:00:00Z"));
    }

    private void givenPendingReview() {
        givenPendingReviewSubmittedBy(submitterId);
    }

    private void givenPendingReviewSubmittedBy(UUID submitter) {
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(view(QueryStatus.PENDING_REVIEW, submitter)));
    }

    private void givenSingleStagePlan() {
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(null, "REVIEWER", 1)))));
    }

    private void givenSingleStagePlanWithMinApprovals(int min) {
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(
                        UUID.randomUUID(), organizationId, true, true, min, false, 1,
                        List.of(new ApproverRule(null, "REVIEWER", 1)),
                        List.of())));
    }

    private void givenTwoStagePlan() {
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(
                        UUID.randomUUID(), organizationId, true, true, 1, false, 2,
                        List.of(
                                new ApproverRule(null, "REVIEWER", 1),
                                new ApproverRule(null, "ADMIN", 2)),
                        List.of())));
    }

    private ReviewPlanSnapshot planWith(List<ApproverRule> approvers) {
        var maxStage = approvers.stream().mapToInt(ApproverRule::stage).max().orElse(0);
        return new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false,
                maxStage, approvers, List.of());
    }

    private ReviewerContext reviewerContext(UserRoleType role) {
        return new ReviewerContext(reviewerId, organizationId, role.name(),
                SystemRolePermissions.of(role));
    }

    private PendingReviewView view(QueryStatus status, UUID submittedBy) {
        return new PendingReviewView(
                queryId, datasourceId, "ds", organizationId, submittedBy, "submitter@example.com",
                "SELECT 1", QueryType.SELECT, status, "justification",
                UUID.randomUUID(), RiskLevel.LOW, 10, "summary", Instant.parse("2025-01-15T10:00:00Z"));
    }

    private PendingReviewView viewOnBehalfOf(UUID submittedBy, UUID onBehalfOf) {
        return new PendingReviewView(
                queryId, datasourceId, "ds", organizationId, submittedBy, "agent@example.com",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, "justification",
                UUID.randomUUID(), RiskLevel.LOW, 10, "summary", Instant.parse("2025-01-15T10:00:00Z"),
                onBehalfOf);
    }

    private ReviewDecisionSnapshot decisionAt(int stage, DecisionType decision, UUID reviewer) {
        return new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, reviewer, decision, "ok",
                stage, Instant.now());
    }

    // ---------------------------------------------------------------- delegation (#622)

    /** A delegation from someone eligible by user rule, covering the query's datasource. */
    private void givenDelegationFrom(UUID delegatorId, String delegatorRole) {
        when(reviewDelegationLookupService.findActiveForDelegate(eq(organizationId), eq(reviewerId),
                any(), any()))
                .thenReturn(List.of(new com.bablsoft.accessflow.core.api.DelegatedIdentity(
                        UUID.randomUUID(), delegatorId, delegatorRole, null, null)));
    }

    @Test
    void delegateApprovesUnderTheDelegatorsRuleAndRecordsBothIdentities() {
        var delegatorId = UUID.randomUUID();
        givenPendingReview();
        // The plan names the DELEGATOR by id; the acting reviewer matches no rule of their own.
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(delegatorId, null, 1)))));
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        givenDelegationFrom(delegatorId, "REVIEWER");
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "covering for you");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        // reviewer_id stays the acting human — that is what keeps one human to one vote.
        assertThat(captor.getValue().reviewerId()).isEqualTo(reviewerId);
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(delegatorId);
        assertThat(captor.getValue().delegationId()).isNotNull();
    }

    @Test
    void ownEligibilityWinsOverADelegationSoNoProvenanceIsRecorded() {
        var delegatorId = UUID.randomUUID();
        givenPendingReview();
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        givenDelegationFrom(delegatorId, "REVIEWER");
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        assertThat(captor.getValue().delegationId()).isNull();
    }

    @Test
    void aDelegateCannotActOnARequestTheDelegatorSubmitted() {
        var delegatorId = UUID.randomUUID();
        // The delegator submitted this query, so their authority must not be borrowable for it.
        givenPendingReviewSubmittedBy(delegatorId);
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(delegatorId, null, 1)))));
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        givenDelegationFrom(delegatorId, "REVIEWER");

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }

    @Test
    void delegatorAsSubmitterOnlyDropsThatIdentityNotTheReviewersOwn() {
        var delegatorId = UUID.randomUUID();
        // Same as above, but the acting reviewer independently matches the REVIEWER role rule —
        // dropping the borrowed identity must not cost them their own eligibility.
        givenPendingReviewSubmittedBy(delegatorId);
        givenSingleStagePlan();
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        givenDelegationFrom(delegatorId, "REVIEWER");
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
    }

    @Test
    void aDelegateCannotAddASecondVoteForADelegatorWhoAlreadyDecided() {
        var delegatorId = UUID.randomUUID();
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(delegatorId, null, 1)))));
        // The delegator already voted personally. The unique index cannot see this — the acting
        // user differs — so the service guard has to.
        when(queryRequestStateService.listDecisions(queryId))
                .thenReturn(List.of(decisionAt(1, DecisionType.APPROVED, delegatorId)));
        givenDelegationFrom(delegatorId, "REVIEWER");

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
    }

    @Test
    void aDelegatorCannotVoteAgainAfterTheirDelegateAlreadyActedForThem() {
        // The mirror case: the borrowed vote landed first, so the delegator's own vote must be
        // refused. Here the acting user IS the delegator.
        var delegateWhoActed = UUID.randomUUID();
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(reviewerId, null, 1)))));
        when(queryRequestStateService.listDecisions(queryId))
                .thenReturn(List.of(new ReviewDecisionSnapshot(UUID.randomUUID(), queryId,
                        delegateWhoActed, DecisionType.APPROVED, "ok", 1, Instant.now(),
                        reviewerId, UUID.randomUUID())));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
    }

    @Test
    void delegationNeverSubstitutesForTheReviewPermission() {
        givenPendingReview();

        // An ANALYST holds no QUERY_REVIEW, so the permission gate rejects them before delegation
        // is ever resolved — stubbing the lookup here would be unnecessary, which is the point.
        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.ANALYST), "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
        verify(reviewDelegationLookupService, never()).findActiveForDelegate(any(), any(), any(), any());
    }

    @Test
    void eligibilityIsEvaluatedPerIdentityNotAcrossIdentities() {
        // Delegator A matches the approver rule; delegator B is the only one in the datasource
        // reviewer scope. Neither identity satisfies BOTH, so the caller must be rejected rather
        // than credited with a mix of the two.
        var delegatorA = UUID.randomUUID();
        var delegatorB = UUID.randomUUID();
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(delegatorA, null, 1)))));
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(reviewDelegationLookupService.findActiveForDelegate(eq(organizationId), eq(reviewerId),
                any(), any()))
                .thenReturn(List.of(
                        new com.bablsoft.accessflow.core.api.DelegatedIdentity(
                                UUID.randomUUID(), delegatorA, "ANALYST", null, null),
                        new com.bablsoft.accessflow.core.api.DelegatedIdentity(
                                UUID.randomUUID(), delegatorB, "ANALYST", null, null)));
        when(reviewerEligibilityService.findEligibleReviewerIds(datasourceId))
                .thenReturn(Optional.of(java.util.Set.of(delegatorB)));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "ok"))
                .isInstanceOf(ReviewerNotEligibleException.class);
    }

    @Test
    void aDelegatedRowSurfacesInTheQueueTaggedWithItsDelegator() {
        var delegatorId = UUID.randomUUID();
        var view = view(QueryStatus.PENDING_REVIEW, submitterId);
        when(reviewDelegationLookupService.findActiveForDelegate(eq(organizationId), eq(reviewerId),
                any(), any()))
                .thenReturn(List.of(new com.bablsoft.accessflow.core.api.DelegatedIdentity(
                        UUID.randomUUID(), delegatorId, "REVIEWER", null, null)));
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(view), 0, 20, 1, 1));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(new ApproverRule(delegatorId, null, 1)))));

        when(userQueryService.findByIds(List.of(delegatorId))).thenReturn(List.of(
                new com.bablsoft.accessflow.core.api.UserView(delegatorId, "alice@example.com",
                        "Alice", UserRoleType.REVIEWER, organizationId, true,
                        com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, null,
                        false, Instant.parse("2025-01-15T10:00:00Z"))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).singleElement().satisfies(row -> {
            assertThat(row.delegatedForUserId()).isEqualTo(delegatorId);
            // Resolved in one batch lookup so the queue badge needs no second round trip.
            assertThat(row.delegatedForDisplayName()).isEqualTo("Alice");
            assertThat(row.delegatedForEmail()).isEqualTo("alice@example.com");
        });
    }

    @Test
    void aReviewersOwnPriorVoteDoesNotBlockTheirRetry() {
        // The one-authority-one-vote guard must not swallow a replay: with min_approvals = 2 the
        // query is still PENDING_REVIEW after the first vote, so a retry reaches prepareDecision.
        givenPendingReview();
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisions(queryId))
                .thenReturn(List.of(decisionAt(1, DecisionType.APPROVED, reviewerId)));
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, true));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "again");

        assertThat(outcome.wasIdempotentReplay()).isTrue();
    }

    @Test
    void aDelegateRetryingTheirOwnDelegatedVoteAlsoReplays() {
        var delegatorId = UUID.randomUUID();
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(
                        UUID.randomUUID(), organizationId, true, true, 2, false, 1,
                        List.of(new ApproverRule(delegatorId, null, 1)), List.of())));
        // Their earlier vote carries on_behalf_of = delegator; it must not lock them out of a retry.
        when(queryRequestStateService.listDecisions(queryId))
                .thenReturn(List.of(new ReviewDecisionSnapshot(UUID.randomUUID(), queryId,
                        reviewerId, DecisionType.APPROVED, "ok", 1, Instant.now(),
                        delegatorId, UUID.randomUUID())));
        givenDelegationFrom(delegatorId, "REVIEWER");
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, true));

        assertThat(service.approve(queryId, reviewerContext(UserRoleType.REVIEWER), "again")
                .wasIdempotentReplay()).isTrue();
    }

    // ---------------------------------------------------------------- queue progress (#1363)

    private com.bablsoft.accessflow.core.api.UserView user(UUID id, String name) {
        return new com.bablsoft.accessflow.core.api.UserView(id, name.toLowerCase() + "@example.com",
                name, UserRoleType.REVIEWER, organizationId, true,
                com.bablsoft.accessflow.core.api.AuthProviderType.LOCAL, null, null, null,
                false, Instant.parse("2025-01-15T10:00:00Z"));
    }

    private void givenQueuePage(PendingReviewView... views) {
        when(queryRequestLookupService.findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), anyBoolean(), any()))
                .thenReturn(new PageResponse<>(List.of(views), 0, 20, views.length, 1));
    }

    @Test
    void listPendingCarriesApprovalProgressAndWhoApproved() {
        var ann = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId, List.of(decisionAt(1, DecisionType.APPROVED, ann))));
        when(userQueryService.findByIds(List.of(ann))).thenReturn(List.of(user(ann, "Ann")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        var progress = page.content().get(0).reviewProgress();
        assertThat(progress.currentStage()).isEqualTo(1);
        assertThat(progress.stagePosition()).isEqualTo(1);
        assertThat(progress.totalStages()).isEqualTo(1);
        assertThat(progress.requiredApprovals()).isEqualTo(2);
        assertThat(progress.approvalsGranted()).isEqualTo(1);
        assertThat(progress.approvers()).singleElement().satisfies(approver -> {
            assertThat(approver.id()).isEqualTo(ann);
            assertThat(approver.displayName()).isEqualTo("Ann");
            assertThat(approver.email()).isEqualTo("ann@example.com");
            assertThat(approver.roleName()).isEqualTo("REVIEWER");
            assertThat(approver.onBehalfOf()).isNull();
        });
    }

    /** #1368: the queue shows the role the approver held when approving, not today's. */
    @Test
    void listPendingShowsTheRoleStoredWithTheApproval() {
        var ann = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlanWithMinApprovals(2);
        var approval = new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, ann,
                DecisionType.APPROVED, "ok", 1, Instant.now(), null, null, "ADMIN");
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId, List.of(approval)));
        when(userQueryService.findByIds(List.of(ann))).thenReturn(List.of(user(ann, "Ann")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content().get(0).reviewProgress().approvers()).singleElement()
                .satisfies(approver -> assertThat(approver.roleName()).isEqualTo("ADMIN"));
    }

    @Test
    void listPendingProgressNamesTheDelegatorOfADelegatedApproval() {
        var delegate = UUID.randomUUID();
        var delegator = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId, List.of(new ReviewDecisionSnapshot(UUID.randomUUID(),
                        queryId, delegate, DecisionType.APPROVED, "ok", 1, Instant.now(),
                        delegator, UUID.randomUUID()))));
        when(userQueryService.findByIds(List.of(delegate, delegator)))
                .thenReturn(List.of(user(delegate, "Dee"), user(delegator, "Olu")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content().get(0).reviewProgress().approvers()).singleElement()
                .satisfies(approver -> {
                    assertThat(approver.displayName()).isEqualTo("Dee");
                    assertThat(approver.onBehalfOf().displayName()).isEqualTo("Olu");
                });
    }

    @Test
    void listPendingProgressCountsAnApproverWhoseAccountIsGoneButDoesNotListThem() {
        var gone = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId, List.of(decisionAt(1, DecisionType.APPROVED, gone))));
        when(userQueryService.findByIds(List.of(gone))).thenReturn(List.of());

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        var progress = page.content().get(0).reviewProgress();
        assertThat(progress.approvalsGranted()).isEqualTo(1);
        assertThat(progress.approvers()).isEmpty();
    }

    @Test
    void listPendingProgressIgnoresDecisionsThatAreNotApprovals() {
        var other = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlanWithMinApprovals(2);
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId,
                        List.of(decisionAt(1, DecisionType.REQUESTED_CHANGES, other))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        var progress = page.content().get(0).reviewProgress();
        assertThat(progress.approvalsGranted()).isZero();
        assertThat(progress.approvers()).isEmpty();
        verify(userQueryService, never()).findByIds(any());
    }

    @Test
    void listPendingProgressUsesTheRoutingOverrideAsTheRequiredCount() {
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        givenSingleStagePlan();
        when(routingDecisionService.findEffectiveMinApprovals(List.of(queryId)))
                .thenReturn(Map.of(queryId, 3));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content().get(0).reviewProgress().requiredApprovals()).isEqualTo(3);
    }

    @Test
    void listPendingProgressReportsTheStageOnAMultiStagePlan() {
        var first = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(first, null, 1),
                        new ApproverRule(null, "REVIEWER", 3)))));
        // Stage 1 is satisfied, so the row waits on the plan's second stage — numbered 3 — with
        // nothing granted there yet.
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId, List.of(decisionAt(1, DecisionType.APPROVED, first))));
        when(userQueryService.findByIds(List.of(first))).thenReturn(List.of(user(first, "Fay")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        var progress = page.content().get(0).reviewProgress();
        assertThat(progress.currentStage()).isEqualTo(3);
        assertThat(progress.stagePosition()).isEqualTo(2);
        assertThat(progress.totalStages()).isEqualTo(2);
        assertThat(progress.approvalsGranted()).isZero();
        assertThat(progress.approvers()).isEmpty();
    }

    /**
     * Plan, decisions, routing override and users each cost one read per page, never per row — and
     * each row still gets its own plan, decisions and override.
     */
    @Test
    void listPendingLoadsItsInputsOncePerPageAndKeepsThemApartPerRow() {
        var secondQueryId = UUID.randomUUID();
        var thirdQueryId = UUID.randomUUID();
        var otherDatasourceId = UUID.randomUUID();
        var planlessDatasourceId = UUID.randomUUID();
        var ann = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId),
                viewFor(secondQueryId, QueryStatus.PENDING_REVIEW, submitterId),
                viewOn(thirdQueryId, otherDatasourceId),
                viewOn(UUID.randomUUID(), planlessDatasourceId));
        givenSingleStagePlanWithMinApprovals(2);
        when(reviewPlanLookupService.findForDatasource(otherDatasourceId))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(UUID.randomUUID(), organizationId,
                        true, true, 4, false, 1,
                        List.of(new ApproverRule(null, "REVIEWER", 1)), List.of())));
        when(reviewPlanLookupService.findForDatasource(planlessDatasourceId))
                .thenReturn(Optional.empty());
        when(queryRequestStateService.listDecisionsByQueryIds(any())).thenReturn(Map.of(
                queryId, List.of(decisionAt(1, DecisionType.APPROVED, ann))));
        when(routingDecisionService.findEffectiveMinApprovals(
                org.mockito.ArgumentMatchers.<java.util.Collection<UUID>>any()))
                .thenReturn(Map.of(secondQueryId, 3));
        when(userQueryService.findByIds(List.of(ann))).thenReturn(List.of(user(ann, "Ann")));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        // The plan-less datasource's row is not actionable and drops out.
        assertThat(page.content()).extracting(row -> row.queryRequestId())
                .containsExactly(queryId, secondQueryId, thirdQueryId);
        assertThat(page.content()).extracting(
                        row -> row.reviewProgress().approvalsGranted(),
                        row -> row.reviewProgress().requiredApprovals(),
                        row -> row.reviewProgress().approvers().size())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, 2, 1),   // one approval, plan minimum
                        org.assertj.core.groups.Tuple.tuple(0, 3, 0),   // same plan, routing override
                        org.assertj.core.groups.Tuple.tuple(0, 4, 0));  // the other datasource's plan
        verify(reviewPlanLookupService, times(1)).findForDatasource(datasourceId);
        verify(reviewPlanLookupService, times(1)).findForDatasource(otherDatasourceId);
        verify(reviewPlanLookupService, times(1)).findForDatasource(planlessDatasourceId);
        verify(queryRequestStateService, times(1)).listDecisionsByQueryIds(any());
        verify(routingDecisionService, times(1)).findEffectiveMinApprovals(
                org.mockito.ArgumentMatchers.<java.util.Collection<UUID>>any());
        verify(userQueryService, times(1)).findByIds(List.of(ann));
        verify(queryRequestStateService, never()).listDecisions(any());
        verify(routingDecisionService, never()).findEffectiveMinApprovals(any(UUID.class));
    }

    private PendingReviewView viewOn(UUID id, UUID onDatasourceId) {
        return new PendingReviewView(
                id, onDatasourceId, "ds", organizationId, submitterId, "submitter@example.com",
                "SELECT 1", QueryType.SELECT, QueryStatus.PENDING_REVIEW, "justification",
                UUID.randomUUID(), RiskLevel.LOW, 10, "summary",
                Instant.parse("2025-01-15T10:00:00Z"));
    }

    // The queue's eligibility re-check reads the same batched inputs; these pin that who sees a
    // row is decided exactly as it was when they were read per row.

    @Test
    void listPendingStageFollowsTheBatchedRoutingOverride() {
        var stageOneApprover = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWith(List.of(
                        new ApproverRule(stageOneApprover, null, 1),
                        new ApproverRule(null, "REVIEWER", 2)))));
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId,
                        List.of(decisionAt(1, DecisionType.APPROVED, stageOneApprover))));
        // The plan's minimum of 1 would open stage 2 to the caller; the override of 2 keeps the
        // query on stage 1, where the caller matches no rule.
        when(routingDecisionService.findEffectiveMinApprovals(List.of(queryId)))
                .thenReturn(Map.of(queryId, 2));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void listPendingDropsABorrowedIdentityWhoseDelegatorAlreadyVotedInTheBatchedDecisions() {
        var delegatorId = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(new ReviewPlanSnapshot(UUID.randomUUID(), organizationId,
                        true, true, 2, false, 1,
                        List.of(new ApproverRule(delegatorId, null, 1)), List.of())));
        givenDelegationFrom(delegatorId, "ANALYST");
        when(queryRequestStateService.listDecisionsByQueryIds(List.of(queryId)))
                .thenReturn(Map.of(queryId,
                        List.of(decisionAt(1, DecisionType.APPROVED, delegatorId))));

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void listPendingLoadsNothingForAnEmptyPage() {
        givenQueuePage();

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
        verify(queryRequestStateService, never()).listDecisionsByQueryIds(any());
        verifyNoInteractions(reviewPlanLookupService, routingDecisionService);
    }

    // --- #1517: a datasource with no review plan ---

    @Test
    void listPendingAsksForPlanlessRowsOnlyForAReviewOverrideHolder() {
        when(queryRequestLookupService.findPendingForReviewer(any(), any(), any(), any(),
                anyBoolean(), any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER), PageRequest.of(0, 20));
        service.listPendingForReviewer(reviewerContext(UserRoleType.ADMIN), PageRequest.of(0, 20));

        verify(queryRequestLookupService).findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), eq(false), any());
        verify(queryRequestLookupService).findPendingForReviewer(eq(organizationId), eq(reviewerId),
                any(), any(), eq(true), any());
    }

    @Test
    void listPendingShowsAPlanlessRowToAReviewOverrideHolderWithoutProgress() {
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.ADMIN),
                PageRequest.of(0, 20));

        assertThat(page.content()).singleElement().satisfies(row -> {
            assertThat(row.queryRequestId()).isEqualTo(queryId);
            assertThat(row.reviewProgress()).isNull();
        });
        verifyNoInteractions(reviewerEligibilityService);
    }

    @Test
    void approveOnAPlanlessDatasourceByAReviewOverrideHolderApprovesInOneStage() {
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.APPROVED, false));

        var outcome = service.approve(queryId, reviewerContext(UserRoleType.ADMIN), "ok");

        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.APPROVED);
        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().stage()).isEqualTo(1);
        assertThat(captor.getValue().minApprovalsRequired()).isEqualTo(1);
        assertThat(captor.getValue().isLastStage()).isTrue();
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
        verify(eventPublisher).publishEvent(any(QueryApprovedEvent.class));
        // Datasource reviewer assignments do not narrow the override, and no delegation is read.
        verifyNoInteractions(reviewerEligibilityService, reviewDelegationLookupService);
    }

    @Test
    void approveOnAPlanlessDatasourceHonoursARoutingOverrideOfTheApprovalCount() {
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(routingDecisionService.findEffectiveMinApprovals(queryId)).thenReturn(Optional.of(2));
        when(queryRequestStateService.recordApprovalAndAdvance(any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(),
                        QueryStatus.PENDING_REVIEW, false));

        service.approve(queryId, reviewerContext(UserRoleType.ADMIN), "ok");

        var captor = ArgumentCaptor.forClass(RecordApprovalCommand.class);
        verify(queryRequestStateService).recordApprovalAndAdvance(captor.capture());
        assertThat(captor.getValue().minApprovalsRequired()).isEqualTo(2);
        verify(eventPublisher, never()).publishEvent(any(QueryApprovedEvent.class));
    }

    @Test
    void rejectOnAPlanlessDatasourceByAReviewOverrideHolderRejects() {
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());
        when(queryRequestStateService.recordRejection(eq(queryId), eq(reviewerId), eq(1), eq("no"),
                any(), any()))
                .thenReturn(new RecordDecisionResult(UUID.randomUUID(), QueryStatus.REJECTED, false));

        var outcome = service.reject(queryId, reviewerContext(UserRoleType.ADMIN), "no");

        assertThat(outcome.resultingStatus()).isEqualTo(QueryStatus.REJECTED);
        verify(eventPublisher).publishEvent(any(QueryRejectedEvent.class));
    }

    @Test
    void approveOnAPlanlessDatasourceWithoutReviewOverrideIsNotEligible() {
        givenPendingReview();
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of());

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.REVIEWER),
                "ok")).isInstanceOf(ReviewerNotEligibleException.class);
        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }

    @Test
    void approveOnAPlanlessDatasourceStillRefusesTheSubmitter() {
        givenPendingReviewSubmittedBy(reviewerId);

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.ADMIN),
                "ok")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(reviewPlanLookupService);
    }

    @Test
    void aDelegationFromAReviewOverrideHolderDoesNotOpenAPlanlessRowToTheDelegate() {
        // #1517: a delegation widens which requests a reviewer may act on; it never lends the
        // override a plan-less request needs.
        var admin = UUID.randomUUID();
        givenQueuePage(view(QueryStatus.PENDING_REVIEW, submitterId));
        when(reviewDelegationLookupService.findActiveForDelegate(eq(organizationId), eq(reviewerId),
                any(), any()))
                .thenReturn(List.of(new com.bablsoft.accessflow.core.api.DelegatedIdentity(
                        UUID.randomUUID(), admin, "ADMIN", null, null)));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        var page = service.listPendingForReviewer(reviewerContext(UserRoleType.REVIEWER),
                PageRequest.of(0, 20));

        assertThat(page.content()).isEmpty();
    }

    @Test
    void approveOnAPlanlessDatasourceRefusesTheHumanAnAgentSubmittedFor() {
        // #874 + #1517: the on-behalf-of principal is a submitter identity even with the override.
        when(queryRequestLookupService.findPendingReview(queryId))
                .thenReturn(Optional.of(viewOnBehalfOf(submitterId, reviewerId)));

        assertThatThrownBy(() -> service.approve(queryId, reviewerContext(UserRoleType.ADMIN),
                "ok")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(reviewPlanLookupService);
        verify(queryRequestStateService, never()).recordApprovalAndAdvance(any());
    }
}
