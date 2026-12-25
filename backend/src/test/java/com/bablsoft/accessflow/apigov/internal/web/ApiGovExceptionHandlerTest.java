package com.bablsoft.accessflow.apigov.internal.web;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateAccessDeniedException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNameAlreadyExistsException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionNotFoundException;
import com.bablsoft.accessflow.apigov.api.IllegalApiConnectorMtlsMaterialException;
import com.bablsoft.accessflow.apigov.api.ApiConnectionTestException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLimitKind;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorQuotaExceededException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorPermissionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiReviewerNotEligibleException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyConcurrentUpdateException;
import com.bablsoft.accessflow.apigov.api.ApiRequestPathNotAllowedException;
import com.bablsoft.accessflow.apigov.api.ApiRoutingPolicyNotFoundException;
import com.bablsoft.accessflow.apigov.api.IllegalApiRoutingPolicyException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotRefreshableException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionAlreadyAcceptedException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaParseException;
import com.bablsoft.accessflow.apigov.api.DuplicateApiConnectorNameException;
import com.bablsoft.accessflow.apigov.api.InvalidApiRecurrenceRuleException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiGovExceptionHandlerTest {

    private ApiGovExceptionHandler handler;

    @BeforeEach
    void setUp() {
        var messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(String.class), any(), any())).thenAnswer(i -> i.getArgument(0));
        handler = new ApiGovExceptionHandler(messageSource);
    }

    @Test
    void requestPathNotAllowedIs422() {
        var pd = handler.handlePathNotAllowed(new ApiRequestPathNotAllowedException());

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.api_request_path_not_allowed");
        assertThat(pd.getProperties()).containsEntry("error", "API_REQUEST_PATH_NOT_ALLOWED");
    }

    @Test
    void invalidRecurrenceIs400WithTheResolvedMessage() {
        var pd = handler.handleInvalidRecurrence(new InvalidApiRecurrenceRuleException("too short"));

        assertProblem(pd, HttpStatus.BAD_REQUEST, "too short", "API_RECURRENCE_INVALID");
    }

    @Test
    void aSecretThatMustBeSuppliedAgainIs422NamingTheField() {
        var pd = handler.handleSecretRequired(
                new com.bablsoft.accessflow.apigov.api.ApiConnectorSecretRequiredException("base_url"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.api_connector_secret_required");
        assertThat(pd.getProperties()).containsEntry("error", "API_CONNECTOR_SECRET_REQUIRED")
                .containsEntry("field", "base_url");
    }

    @Test
    void aCredentialAmongTheDefaultHeadersIs422NamingTheHeader() {
        var pd = handler.handleIllegalHeader(
                new com.bablsoft.accessflow.apigov.api.IllegalApiConnectorHeaderException("Authorization"));

        assertThat(pd.getStatus()).isEqualTo(422);
        assertThat(pd.getDetail()).isEqualTo("error.api_connector_credential_header");
        assertThat(pd.getProperties()).containsEntry("error", "API_CONNECTOR_HEADER_NOT_ALLOWED")
                .containsEntry("header", "Authorization");
    }

    @Test
    void connectorNotFoundIs404() {
        var pd = handler.handleConnectorNotFound(new ApiConnectorNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_CONNECTOR_NOT_FOUND");
    }

    @Test
    void callTemplateErrorsMapToTheirStatusAndCode() {
        var id = UUID.randomUUID();
        assertProblem(handler.handleCallTemplateNotFound(new ApiCallTemplateNotFoundException(id)),
                HttpStatus.NOT_FOUND, "error.api_call_template_not_found", "API_CALL_TEMPLATE_NOT_FOUND");
        assertProblem(handler.handleCallTemplateVersionNotFound(
                        new ApiCallTemplateVersionNotFoundException(id, id)),
                HttpStatus.NOT_FOUND, "error.api_call_template_version_not_found",
                "API_CALL_TEMPLATE_VERSION_NOT_FOUND");
        assertProblem(handler.handleCallTemplateAccessDenied(new ApiCallTemplateAccessDeniedException(id)),
                HttpStatus.FORBIDDEN, "error.api_call_template_access_denied", "API_CALL_TEMPLATE_FORBIDDEN");
        assertProblem(handler.handleCallTemplateNameConflict(
                        new ApiCallTemplateNameAlreadyExistsException("weekly")),
                HttpStatus.CONFLICT, "error.api_call_template_name_conflict",
                "API_CALL_TEMPLATE_NAME_CONFLICT");
    }

    private static void assertProblem(ProblemDetail pd, HttpStatus status, String detail, String error) {
        assertThat(pd.getStatus()).isEqualTo(status.value());
        assertThat(pd.getDetail()).isEqualTo(detail);
        assertThat(pd.getProperties()).containsEntry("error", error).containsKey("timestamp");
    }

    @Test
    void routingPolicyNotFoundIs404() {
        var pd = handler.handleRoutingPolicyNotFound(new ApiRoutingPolicyNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_routing_policy_not_found");
        assertThat(pd.getProperties()).containsEntry("error", "API_ROUTING_POLICY_NOT_FOUND");
    }

    @Test
    void illegalRoutingPolicyIs422WithTheResolvedMessage() {
        var pd = handler.handleIllegalRoutingPolicy(new IllegalApiRoutingPolicyException("Unknown HTTP verb: FETCH"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("Unknown HTTP verb: FETCH");
        assertThat(pd.getProperties()).containsEntry("error", "ILLEGAL_API_ROUTING_POLICY");
    }

    @Test
    void routingPolicyConcurrentUpdateIs409() {
        var pd = handler.handleRoutingPolicyConcurrentUpdate(
                new ApiRoutingPolicyConcurrentUpdateException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_routing_policy_concurrent_update");
        assertThat(pd.getProperties()).containsEntry("error", "API_ROUTING_POLICY_CONCURRENT_UPDATE");
    }

    @Test
    void connectorQuotaExceededIs429WithRetryProperties() {
        var until = Instant.parse("2026-11-09T10:00:20Z");
        var pd = handler.handleConnectorQuotaExceeded(new ApiConnectorQuotaExceededException(
                UUID.randomUUID(), ApiConnectorLimitKind.USER_MINUTE, 20, until));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_connector_quota_exceeded");
        assertThat(pd.getProperties())
                .containsEntry("error", "API_CONNECTOR_QUOTA_EXCEEDED")
                .containsEntry("limitKind", "USER_MINUTE")
                .containsEntry("retryAfterSeconds", 20L)
                .containsEntry("throttledUntil", "2026-11-09T10:00:20Z")
                .containsEntry("queuedForRetry", true);
    }

    @Test
    void illegalMtlsMaterialIs422WithReason() {
        var pd = handler.handleIllegalMtlsMaterial(new IllegalApiConnectorMtlsMaterialException("key_mismatch"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_connector_mtls_invalid");
        assertThat(pd.getProperties())
                .containsEntry("error", "API_CONNECTOR_MTLS_INVALID")
                .containsEntry("reason", "key_mismatch");
    }

    @Test
    void schemaNotFoundIs404() {
        var pd = handler.handleSchemaNotFound(new ApiSchemaNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    void schemaNotRefreshableIs422() {
        var pd = handler.handleSchemaNotRefreshable(new ApiSchemaNotRefreshableException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_SCHEMA_NOT_REFRESHABLE");
    }

    @Test
    void schemaRevisionNotFoundIs404() {
        var pd = handler.handleSchemaRevisionNotFound(new ApiSchemaRevisionNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_SCHEMA_REVISION_NOT_FOUND");
    }

    @Test
    void schemaRevisionAlreadyAcceptedIs409() {
        var pd = handler.handleSchemaRevisionAlreadyAccepted(
                new ApiSchemaRevisionAlreadyAcceptedException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_SCHEMA_REVISION_ALREADY_ACCEPTED");
    }

    @Test
    void schemaDriftFindingNotFoundIs404() {
        var pd = handler.handleSchemaDriftFindingNotFound(
                new ApiSchemaDriftFindingNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_SCHEMA_DRIFT_FINDING_NOT_FOUND");
    }

    @Test
    void permissionNotFoundIs404() {
        var pd = handler.handlePermissionNotFound(new ApiConnectorPermissionNotFoundException(UUID.randomUUID()));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
    }

    @Test
    void duplicateNameIs409() {
        var pd = handler.handleDuplicateName(new DuplicateApiConnectorNameException("x"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    void schemaParseIs422WithReason() {
        var pd = handler.handleSchemaParse(new ApiSchemaParseException("bad doc"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getProperties()).containsEntry("reason", "bad doc");
    }

    @Test
    void schemaFetchIs422WithReason() {
        var pd = handler.handleSchemaFetch(new ApiSchemaFetchException("404"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_SCHEMA_FETCH_ERROR");
        assertThat(pd.getProperties()).containsEntry("reason", "404");
    }

    @Test
    void connectionTestIs502WithReason() {
        var pd = handler.handleConnectionTest(new ApiConnectionTestException("refused"));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY.value());
        assertThat(pd.getProperties()).containsEntry("reason", "refused");
    }

    @Test
    void reviewerNotEligibleIs403() {
        // Without this mapping the feature's own authorization check falls through to the global
        // catch-all and answers 500 with an ERROR-level log on every denial (#622).
        var pd = handler.handleReviewerNotEligible(
                new ApiReviewerNotEligibleException(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(pd.getProperties()).containsEntry("error", "API_REVIEWER_NOT_ELIGIBLE");
    }

    @Test
    void replayOperationUnavailableIs422WithOperationId() {
        var pd = handler.handleReplayOperationUnavailable(
                new com.bablsoft.accessflow.apigov.api.ApiReplayOperationUnavailableException("createCharge"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_replay_operation_unavailable");
        assertThat(pd.getProperties()).containsEntry("error", "API_REPLAY_OPERATION_UNAVAILABLE");
        assertThat(pd.getProperties()).containsEntry("operationId", "createCharge");
    }

    @Test
    void responseDiffNotAvailableIs404WithApiRequestId() {
        var id = java.util.UUID.randomUUID();
        var pd = handler.handleResponseDiffNotAvailable(
                new com.bablsoft.accessflow.apigov.api.ApiResponseDiffNotAvailableException(id));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_response_diff_not_available");
        assertThat(pd.getProperties()).containsEntry("error", "API_RESPONSE_DIFF_NOT_AVAILABLE");
        assertThat(pd.getProperties()).containsEntry("apiRequestId", id);
    }

    @Test
    void responseDiffIncompatibleIs422() {
        var pd = handler.handleResponseDiffIncompatible(
                new com.bablsoft.accessflow.apigov.api.ApiResponseDiffIncompatibleException(
                        java.util.UUID.randomUUID(), java.util.UUID.randomUUID()));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_response_diff_incompatible");
        assertThat(pd.getProperties()).containsEntry("error", "API_RESPONSE_DIFF_INCOMPATIBLE");
    }

    @Test
    void responseDiffUnsupportedIs422WithContentType() {
        var pd = handler.handleResponseDiffUnsupported(
                new com.bablsoft.accessflow.apigov.api.ApiResponseDiffUnsupportedException("text/csv"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_response_diff_unsupported");
        assertThat(pd.getProperties()).containsEntry("error", "API_RESPONSE_DIFF_UNSUPPORTED");
        assertThat(pd.getProperties()).containsEntry("contentType", "text/csv");
    }

    @Test
    void invalidDiffAgainstIs400() {
        var pd = handler.handleInvalidDiffAgainst(new InvalidDiffAgainstException("latest"));

        assertThat(pd.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(pd.getProperties()).containsEntry("error", "VALIDATION_ERROR");
    }

    @Test
    void usageRangeInvalidIs422WithMaxDays() {
        var pd = handler.handleUsageRangeInvalid(
                new com.bablsoft.accessflow.apigov.api.IllegalApiUsageRangeException("too long", 92));
        assertThat(pd.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT.value());
        assertThat(pd.getDetail()).isEqualTo("error.api_usage_range_invalid");
        assertThat(pd.getProperties())
                .containsEntry("error", "API_USAGE_RANGE_INVALID")
                .containsEntry("maxDays", 92);
    }
}
