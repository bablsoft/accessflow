package com.bablsoft.accessflow.deploygov.internal.web;

import com.bablsoft.accessflow.deploygov.api.DeploymentBreakGlassNotAllowedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentEnvironmentSortOrderConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueriesReplayMismatchException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryInvalidException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentFreezeWindowNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateQueryInvalidException;
import com.bablsoft.accessflow.deploygov.api.InvalidDeploymentMetricsPeriodException;
import com.bablsoft.accessflow.deploygov.api.DeploymentConfirmationInProgressException;
import com.bablsoft.accessflow.deploygov.api.DeploymentLinkedQueryFailedException;
import com.bablsoft.accessflow.deploygov.api.DeploymentNotReleasableException;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcomeConflictException;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleLimitException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationNotRunningException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPermissionNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewSelfAcknowledgeException;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestPermissionException;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerNotEligibleException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRoutingPolicyNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRoutingPolicyPriorityConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentSelfApprovalException;
import com.bablsoft.accessflow.deploygov.api.DuplicateDeploymentEnvironmentNameException;
import com.bablsoft.accessflow.deploygov.api.DuplicateDeploymentPipelineNameException;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentFreezeWindowException;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRequestStateException;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentRoutingPolicyException;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentVerificationConfigException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import com.bablsoft.accessflow.core.api.QueryStatus;
import org.springframework.http.HttpStatus;

import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeploygovExceptionHandlerTest {

    private DeploygovExceptionHandler handler;

    @BeforeEach
    void setUp() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(String.class), any(), any()))
                .thenAnswer(inv -> inv.getArgument(0));
        handler = new DeploygovExceptionHandler(messageSource);
    }

    @Test
    void environmentSortOrderConflictIs409WithThePosition() {
        var pd = handler.handleEnvironmentSortOrderConflict(
                new DeploymentEnvironmentSortOrderConflictException(4));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_ENVIRONMENT_SORT_ORDER_CONFLICT")
                .containsEntry("sortOrder", 4);
        assertThat(pd.getDetail()).isEqualTo("error.deployment_environment_sort_order_conflict");
    }

    @Test
    void linkedQueryNotFoundIs404WithTheIdInTheDetail() {
        var id = UUID.randomUUID();
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(eq("error.deployment_linked_query_not_found"),
                eq(new Object[]{id}), any())).thenReturn("Linked query request " + id + " was not found");
        var pd = new DeploygovExceptionHandler(messageSource)
                .handleLinkedQueryNotFound(new DeploymentLinkedQueryNotFoundException(id));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_LINKED_QUERY_NOT_FOUND")
                .doesNotContainKey("reason");
        assertThat(pd.getDetail()).contains(id.toString());
    }

    /** #1031: a hidden id and an unknown id produce the same body, bar the echoed id and clock. */
    @Test
    void linkedQueryNotFoundBodiesDifferOnlyInTheEchoedId() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(eq("error.deployment_linked_query_not_found"), any(), any()))
                .thenAnswer(inv -> "Linked query request " + ((Object[]) inv.getArgument(1))[0]
                        + " was not found");
        var withMessages = new DeploygovExceptionHandler(messageSource);
        var hidden = UUID.randomUUID();
        var unknown = UUID.randomUUID();

        var a = withMessages.handleLinkedQueryNotFound(new DeploymentLinkedQueryNotFoundException(hidden));
        var b = withMessages.handleLinkedQueryNotFound(new DeploymentLinkedQueryNotFoundException(unknown));

        assertThat(a.getStatus()).isEqualTo(b.getStatus());
        assertThat(a.getDetail().replace(hidden.toString(), "<id>"))
                .isEqualTo(b.getDetail().replace(unknown.toString(), "<id>"));
        assertThat(a.getProperties().keySet()).isEqualTo(b.getProperties().keySet());
        assertThat(a.getProperties().get("error")).isEqualTo(b.getProperties().get("error"));
    }

    @Test
    void linkedQueryInvalidIs422WithASnakeCaseReasonPerCase() {
        var id = UUID.randomUUID();
        for (var reason : DeploymentLinkedQueryInvalidException.Reason.values()) {
            var pd = handler.handleLinkedQueryInvalid(
                    new DeploymentLinkedQueryInvalidException(id, reason));

            var key = reason.name().toLowerCase(java.util.Locale.ROOT);
            assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
            assertThat(pd.getProperties())
                    .containsEntry("error", "DEPLOYMENT_LINKED_QUERY_INVALID")
                    .containsEntry("reason", key)
                    .containsEntry("queryRequestId", id.toString());
            assertThat(pd.getDetail()).isEqualTo("error.deployment_linked_query_invalid." + key);
        }
    }

    @Test
    void linkedQueriesReplayMismatchIs409() {
        var pd = handler.handleLinkedQueriesReplayMismatch(
                new DeploymentLinkedQueriesReplayMismatchException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_LINKED_QUERIES_REPLAY_MISMATCH");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_linked_queries_replay_mismatch");
    }

    @Test
    void illegalVerificationConfigIs422WithReasonAndCheckName() {
        var pd = handler.handleIllegalVerificationConfig(
                new IllegalDeploymentVerificationConfigException("restricted_address", "health"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_VERIFICATION_INVALID")
                .containsEntry("reason", "restricted_address")
                .containsEntry("checkName", "health")
                .containsKey("timestamp");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_verification_invalid");
    }

    @Test
    void illegalVerificationConfigOmitsCheckNameForAConfigLevelRule() {
        var pd = handler.handleIllegalVerificationConfig(
                new IllegalDeploymentVerificationConfigException("window_out_of_range", null));

        assertThat(pd.getProperties())
                .containsEntry("reason", "window_out_of_range")
                .doesNotContainKey("checkName");
    }

    @Test
    void pipelineNotFoundIs404() {
        var pd = handler.handlePipelineNotFound(
                new DeploymentPipelineNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_PIPELINE_NOT_FOUND");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_pipeline_not_found");
        assertThat(pd.getProperties()).containsKey("timestamp");
    }

    @Test
    void duplicatePipelineNameIs409() {
        var pd = handler.handleDuplicatePipelineName(
                new DuplicateDeploymentPipelineNameException("payments-api"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_PIPELINE_DUPLICATE_NAME");
    }

    @Test
    void environmentNotFoundIs404() {
        var pd = handler.handleEnvironmentNotFound(
                new DeploymentEnvironmentNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_ENVIRONMENT_NOT_FOUND");
    }

    @Test
    void duplicateEnvironmentNameIs409() {
        var pd = handler.handleDuplicateEnvironmentName(
                new DuplicateDeploymentEnvironmentNameException("production"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_ENVIRONMENT_DUPLICATE_NAME");
    }

    @Test
    void permissionNotFoundIs404() {
        var pd = handler.handlePermissionNotFound(
                new DeploymentPermissionNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_PERMISSION_NOT_FOUND");
    }

    @Test
    void freezeWindowNotFoundIs404() {
        var pd = handler.handleFreezeWindowNotFound(
                new DeploymentFreezeWindowNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_FREEZE_WINDOW_NOT_FOUND");
    }

    @Test
    void illegalFreezeWindowIs400AndPassesThrowSiteMessageThrough() {
        var pd = handler.handleIllegalFreezeWindow(
                new IllegalDeploymentFreezeWindowException("already localized"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_FREEZE_WINDOW_INVALID");
        assertThat(pd.getDetail()).isEqualTo("already localized");
    }

    @Test
    void requestNotFoundIs404() {
        var pd = handler.handleRequestNotFound(
                new DeploymentRequestNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_REQUEST_NOT_FOUND");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_request_not_found");
    }

    @Test
    void illegalRequestStateIs409AndCarriesTheCurrentStatus() {
        var pd = handler.handleIllegalRequestState(new IllegalDeploymentRequestStateException(
                QueryStatus.EXECUTED, QueryStatus.CANCELLED));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_REQUEST_INVALID_STATE");
        assertThat(pd.getProperties()).containsEntry("currentStatus", "EXECUTED");
    }

    @Test
    void illegalRequestStateOmitsTheStatusWhenAbsent() {
        var pd = handler.handleIllegalRequestState(
                new IllegalDeploymentRequestStateException(null, "no status"));

        assertThat(pd.getProperties()).doesNotContainKey("currentStatus");
    }

    @Test
    void requestPermissionDeniedIs403() {
        var pd = handler.handleRequestPermission(
                new DeploymentRequestPermissionException("nope"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_REQUEST_PERMISSION_DENIED");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_request_permission_denied");
    }

    @Test
    void selfApprovalIs409() {
        var pd = handler.handleSelfApproval(new DeploymentSelfApprovalException());

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_REQUEST_SELF_APPROVAL");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_request_self_approval");
    }

    @Test
    void reviewerNotEligibleIs403() {
        var pd = handler.handleReviewerNotEligible(
                new DeploymentReviewerNotEligibleException(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_REVIEWER_NOT_ELIGIBLE");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_reviewer_not_eligible");
    }

    @Test
    void breakGlassNotAllowedIs403() {
        var pd = handler.handleBreakGlassNotAllowed(
                new DeploymentBreakGlassNotAllowedException("no grant"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_BREAK_GLASS_NOT_ALLOWED");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_break_glass_not_allowed");
    }

    @Test
    void routingPolicyNotFoundIs404() {
        var pd = handler.handleRoutingPolicyNotFound(
                new DeploymentRoutingPolicyNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_ROUTING_POLICY_NOT_FOUND");
    }

    @Test
    void routingPolicyPriorityConflictIs409() {
        var pd = handler.handleRoutingPolicyPriority(
                new DeploymentRoutingPolicyPriorityConflictException(10));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_ROUTING_POLICY_PRIORITY_CONFLICT");
    }

    @Test
    void illegalRoutingPolicyIs400AndPassesThrowSiteMessageThrough() {
        var pd = handler.handleIllegalRoutingPolicy(
                new IllegalDeploymentRoutingPolicyException("already localized"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_ROUTING_POLICY_INVALID");
        assertThat(pd.getDetail()).isEqualTo("already localized");
    }

    @Test
    void gateQueryInvalidIs400() {
        var pd = handler.handleGateQueryInvalid(new DeploymentGateQueryInvalidException());

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_GATE_QUERY_INVALID");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_gate_query_invalid");
    }

    @Test
    void metricsPeriodInvalidIs400() {
        var pd = handler.handleMetricsPeriodInvalid(new InvalidDeploymentMetricsPeriodException());

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_METRICS_PERIOD_INVALID");
        assertThat(pd.getDetail()).isEqualTo("error.deployment_metrics_period_invalid");
    }

    @Test
    void notReleasableIs409AndCarriesTheCurrentStatus() {
        var pd = handler.handleNotReleasable(
                new DeploymentNotReleasableException(UUID.randomUUID(), QueryStatus.APPROVED));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_NOT_RELEASABLE");
        assertThat(pd.getProperties()).containsEntry("currentStatus", "APPROVED");
    }

    @Test
    void linkedQueryFailedIs409AndCarriesTheFailingLink() {
        var queryId = UUID.randomUUID();
        var pd = handler.handleLinkedQueryFailed(new DeploymentLinkedQueryFailedException(
                UUID.randomUUID(), queryId, 2, QueryStatus.FAILED));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_LINKED_QUERY_FAILED")
                .containsEntry("queryRequestId", queryId.toString())
                .containsEntry("sequenceOrder", 2)
                .containsEntry("queryStatus", "FAILED");
    }

    @Test
    void linkedQueryFailedDetailRendersTheLinkFromTheRealBundle() {
        var bundle = new ResourceBundleMessageSource();
        bundle.setBasename("i18n/messages");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        var queryId = UUID.randomUUID();
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            var pd = new DeploygovExceptionHandler(bundle).handleLinkedQueryFailed(
                    new DeploymentLinkedQueryFailedException(UUID.randomUUID(), queryId, 1, null));
            assertThat(pd.getDetail()).contains(queryId.toString()).contains("position 1")
                    .contains("UNKNOWN");
            assertThat(new DeploygovExceptionHandler(bundle).handleConfirmationInProgress(
                    new DeploymentConfirmationInProgressException(UUID.randomUUID())).getDetail())
                    .doesNotContain("''");
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void linkedQueryFailedWithAnUnknownStatusOmitsIt() {
        var pd = handler.handleLinkedQueryFailed(new DeploymentLinkedQueryFailedException(
                UUID.randomUUID(), UUID.randomUUID(), 0, null));

        assertThat(pd.getProperties()).doesNotContainKey("queryStatus");
    }

    @Test
    void confirmationInProgressIs409() {
        var pd = handler.handleConfirmationInProgress(
                new DeploymentConfirmationInProgressException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_CONFIRMATION_IN_PROGRESS");
    }

    @Test
    void outcomeConflictIs409() {
        var pd = handler.handleOutcomeConflict(new DeploymentOutcomeConflictException(
                UUID.randomUUID(), DeploymentOutcome.SUCCEEDED, DeploymentOutcome.FAILED));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "DEPLOYMENT_OUTCOME_CONFLICT");
    }

    @Test
    void verificationNotRunningIs409WithTheCurrentVerificationStatus() {
        var pd = handler.handleVerificationNotRunning(
                new DeploymentVerificationNotRunningException(UUID.randomUUID(),
                        VerificationStatus.PASSED));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_VERIFICATION_NOT_RUNNING")
                .containsEntry("verificationStatus", "PASSED");
        assertThat(handler.handleVerificationNotRunning(
                new DeploymentVerificationNotRunningException(UUID.randomUUID(), null))
                .getProperties()).doesNotContainKey("verificationStatus");
    }

    @Test
    void verificationSampleConflictIs409WithTheStepKey() {
        var pd = handler.handleVerificationSampleConflict(
                new DeploymentVerificationSampleConflictException(UUID.randomUUID(), "canary-2"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_VERIFICATION_SAMPLE_CONFLICT")
                .containsEntry("stepKey", "canary-2");
    }

    @Test
    void verificationSampleLimitIs409WithTheLimit() {
        var pd = handler.handleVerificationSampleLimit(
                new DeploymentVerificationSampleLimitException(UUID.randomUUID(), 500));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_VERIFICATION_SAMPLE_LIMIT")
                .containsEntry("limit", 500);
    }

    @Test
    void rollbackReviewNotFoundIs404() {
        var pd = handler.handleRollbackReviewNotFound(
                new DeploymentRollbackReviewNotFoundException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_ROLLBACK_REVIEW_NOT_FOUND");
    }

    @Test
    void rollbackSelfAcknowledgeIs409() {
        var pd = handler.handleRollbackSelfAcknowledge(
                new DeploymentRollbackReviewSelfAcknowledgeException(UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties())
                .containsEntry("error", "DEPLOYMENT_ROLLBACK_REVIEW_SELF_ACKNOWLEDGE");
    }
}
