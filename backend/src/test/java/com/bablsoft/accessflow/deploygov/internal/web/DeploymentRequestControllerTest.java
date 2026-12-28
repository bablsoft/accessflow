package com.bablsoft.accessflow.deploygov.internal.web;


import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SubmissionReason;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestListFilter;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.VerificationCheckKind;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.internal.DeploygovAuditWriter;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestSubmissionResult;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewDecisionView;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewerRef;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewProgressView;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewService;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeploymentRequestControllerTest {

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID pipelineId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    private DeploymentRequestService requestService;
    private DeploymentReviewService reviewService;
    private DeploygovAuditWriter auditWriter;
    private DeploymentRequestController controller;
    private OnBehalfOfPrincipalService onBehalfOfPrincipalService;

    @BeforeEach
    void setUp() {
        requestService = mock(DeploymentRequestService.class);
        reviewService = mock(DeploymentReviewService.class);
        auditWriter = mock(DeploygovAuditWriter.class);
        onBehalfOfPrincipalService = mock(OnBehalfOfPrincipalService.class);
        controller = new DeploymentRequestController(requestService, reviewService, auditWriter,
                onBehalfOfPrincipalService);
        // The controller delegates the visibility question to the service; mirror the real rule.
        lenient().when(requestService.canViewAll(any())).thenAnswer(invocation -> {
            Set<Permission> permissions = invocation.getArgument(0);
            return permissions.contains(Permission.QUERY_ADMIN)
                    || permissions.contains(Permission.DEPLOYMENT_REVIEW);
        });
    }

    @Test
    void submitAnswers202OnCreateAndPassesTheCallerContext() {
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));

        var response = controller.submit(submitBody(), auth(false),
                new RequestAuditContext("10.0.0.1", "curl/8"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().version()).isEqualTo("2.4.1");
        // The view rides back on the submission result - no second read, so a replay by a user who
        // could not read the original request still gets a body.
        verify(requestService, never()).get(any(), any(), any(), any());
        var captor = ArgumentCaptor.forClass(SubmitDeploymentRequestCommand.class);
        verify(requestService).submit(captor.capture());
        assertThat(captor.getValue().organizationId()).isEqualTo(orgId);
        assertThat(captor.getValue().submitterUserId()).isEqualTo(userId);
        assertThat(captor.getValue().submittedIp()).isEqualTo("10.0.0.1");
        assertThat(captor.getValue().admin()).isFalse();
        assertThat(captor.getValue().environment()).isEqualTo("production");
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
    }

    /** #874: the principal the filter parked is stamped on the command. */
    @Test
    void submitStampsTheOnBehalfOfPrincipal() {
        var alice = UUID.randomUUID();
        when(onBehalfOfPrincipalService.current()).thenReturn(Optional.of(alice));
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));

        controller.submit(submitBody(), auth(false), new RequestAuditContext("10.0.0.1", "curl/8"));

        var captor = ArgumentCaptor.forClass(SubmitDeploymentRequestCommand.class);
        verify(requestService).submit(captor.capture());
        assertThat(captor.getValue().onBehalfOfUserId()).isEqualTo(alice);
    }

    @Test
    void submitAnswers200OnAnIdempotentReplay() {
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), true));

        var response = controller.submit(submitBody(), auth(false),
                new RequestAuditContext(null, null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void submitMarksAQueryAdminCallerAsAdmin() {
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));

        controller.submit(submitBody(), auth(true), new RequestAuditContext(null, null));

        var captor = ArgumentCaptor.forClass(SubmitDeploymentRequestCommand.class);
        verify(requestService).submit(captor.capture());
        assertThat(captor.getValue().admin()).isTrue();
    }

    /** #1031: the query-list visibility rule rides on the command for the link check. */
    @Test
    void submitPassesQueryWideVisibilityOnlyToQueryViewAllHolders() {
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));
        var audit = new RequestAuditContext(null, null);

        controller.submit(submitBody(), auth(Set.of()), audit);
        // Reviewing is not reading: QUERY_REVIEW alone must not unlock someone else's query.
        controller.submit(submitBody(), auth(Set.of(Permission.QUERY_REVIEW)), audit);
        controller.submit(submitBody(), auth(Set.of(Permission.QUERY_VIEW_ALL)), audit);

        var captor = ArgumentCaptor.forClass(SubmitDeploymentRequestCommand.class);
        verify(requestService, org.mockito.Mockito.times(3)).submit(captor.capture());
        assertThat(captor.getAllValues()).extracting(SubmitDeploymentRequestCommand::canViewAllQueries)
                .containsExactly(false, false, true);
    }

    @Test
    void submitForwardsTheLinkedQueryIdsInOrder() {
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        var body = new SubmitDeploymentRequestRequest(UUID.randomUUID(), "production", "2.4.1",
                null, null, null, "run-1", null, null, null, null, List.of(b, a));

        controller.submit(body, auth(false), new RequestAuditContext(null, null));

        var captor = ArgumentCaptor.forClass(SubmitDeploymentRequestCommand.class);
        verify(requestService).submit(captor.capture());
        assertThat(captor.getValue().queryRequestIds()).containsExactly(b, a);
    }

    @Test
    void listHardScopesANonAdminToTheirOwnSubmissions() {
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(view()), 0, 20, 1, 1));

        var page = controller.list(QueryStatus.APPROVED, pipelineId, "production", "2.4.1",
                UUID.randomUUID(), null, null, null, auth(false), Pageable.ofSize(20));

        assertThat(page.content()).hasSize(1);
        var captor = ArgumentCaptor.forClass(DeploymentRequestListFilter.class);
        verify(requestService).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(userId);
        assertThat(captor.getValue().organizationId()).isEqualTo(orgId);
        assertThat(captor.getValue().pipelineId()).isEqualTo(pipelineId);
        assertThat(captor.getValue().environment()).isEqualTo("production");
        assertThat(captor.getValue().version()).isEqualTo("2.4.1");
        assertThat(captor.getValue().status()).isEqualTo(QueryStatus.APPROVED);
    }

    @Test
    void listHonoursSubmittedByForAnAdmin() {
        var other = UUID.randomUUID();
        var from = Instant.parse("2026-01-01T00:00:00Z");
        var to = Instant.parse("2026-02-01T00:00:00Z");
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        controller.list(null, null, null, null, other, from, to, null, auth(true),
                Pageable.ofSize(20));

        var captor = ArgumentCaptor.forClass(DeploymentRequestListFilter.class);
        verify(requestService).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(other);
        assertThat(captor.getValue().from()).isEqualTo(from);
        assertThat(captor.getValue().to()).isEqualTo(to);
    }

    @Test
    void listLeavesAnAdminUnscopedWhenNoSubmitterIsGiven() {
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        controller.list(null, null, null, null, null, null, null, null, auth(true),
                Pageable.ofSize(20));

        var captor = ArgumentCaptor.forClass(DeploymentRequestListFilter.class);
        verify(requestService).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isNull();
    }

    @Test
    void listPassesTheQueryRequestIdThroughAndStillScopesANonReviewer() {
        var queryRequestId = UUID.randomUUID();
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        controller.list(null, null, null, null, null, null, null, queryRequestId, auth(false),
                Pageable.ofSize(20));

        var captor = ArgumentCaptor.forClass(DeploymentRequestListFilter.class);
        verify(requestService).list(captor.capture(), any());
        assertThat(captor.getValue().queryRequestId()).isEqualTo(queryRequestId);
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(userId);
    }

    @Test
    void listDoesNotHardScopeADeploymentReviewer() {
        var other = UUID.randomUUID();
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        controller.list(null, null, null, null, other, null, null, null,
                auth(Set.of(Permission.DEPLOYMENT_REVIEW)), Pageable.ofSize(20));

        // A reviewer can read any request by id, so the list must not hide those same requests.
        var captor = ArgumentCaptor.forClass(DeploymentRequestListFilter.class);
        verify(requestService).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(other);
    }

    @Test
    void getMapsTheDetailView() {
        when(requestService.get(requestId, orgId, userId, Set.of())).thenReturn(view());

        var response = controller.get(requestId, auth(false));

        assertThat(response.id()).isEqualTo(requestId);
        assertThat(response.pipelineName()).isEqualTo("payments-api");
        assertThat(response.aiRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(response.decisions()).isEmpty();
        assertThat(response.canReview()).isFalse();
    }

    @Test
    void getNamesEachReviewerOnTheWireAndOmitsTheNameOfAReviewerWhoIsGone() {
        // Mirrors spring.jackson: SNAKE_CASE naming, nulls omitted.
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(
                        JsonInclude.Include.NON_NULL))
                .build();
        var bob = UUID.randomUUID();
        var gone = UUID.randomUUID();
        var decidedAt = Instant.parse("2026-08-21T18:00:00Z");
        when(requestService.get(requestId, orgId, userId, Set.of())).thenReturn(view(List.of(
                new DeploymentReviewDecisionView(UUID.randomUUID(), bob, "bob@example.com", "Bob",
                        DecisionType.APPROVED, "lgtm", 1, decidedAt),
                new DeploymentReviewDecisionView(UUID.randomUUID(), gone, null, null,
                        DecisionType.APPROVED, null, 1, decidedAt))));

        var decisions = mapper.readTree(mapper.writeValueAsString(
                controller.get(requestId, auth(false)))).get("decisions");

        assertThat(decisions.get(0).get("reviewer_id").asString()).isEqualTo(bob.toString());
        assertThat(decisions.get(0).get("reviewer_email").asString()).isEqualTo("bob@example.com");
        assertThat(decisions.get(0).get("reviewer_display_name").asString()).isEqualTo("Bob");
        assertThat(decisions.get(1).get("reviewer_id").asString()).isEqualTo(gone.toString());
        assertThat(decisions.get(1).has("reviewer_email")).isFalse();
        assertThat(decisions.get(1).has("reviewer_display_name")).isFalse();
    }

    @Test
    void getPutsTheReviewerRoleAndTheReviewProgressOnTheWire() {
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(
                        JsonInclude.Include.NON_NULL))
                .build();
        var bob = UUID.randomUUID();
        var carol = UUID.randomUUID();
        var decision = new DeploymentReviewDecisionView(UUID.randomUUID(), bob, "bob@example.com",
                "Bob", DecisionType.APPROVED, "lgtm", 1, Instant.parse("2026-08-21T18:00:00Z"),
                new DeploymentReviewerRef(bob, "bob@example.com", "Bob", "REVIEWER"));
        var progress = new DeploymentReviewProgressView(1, 2, List.of(
                new DeploymentReviewProgressView.Stage(1, 1,
                        DeploymentReviewProgressView.StageState.CURRENT, List.of(
                        new DeploymentReviewProgressView.PendingApprover(new DeploymentReviewerRef(
                                carol, "carol@example.com", "Carol", "ADMIN"), null),
                        new DeploymentReviewProgressView.PendingApprover(null, "REVIEWER")))));
        when(requestService.get(requestId, orgId, userId, Set.of()))
                .thenReturn(view(List.of(decision), progress));

        var body = mapper.readTree(mapper.writeValueAsString(controller.get(requestId, auth(false))));

        var reviewer = body.get("decisions").get(0).get("reviewer");
        assertThat(reviewer.get("id").asString()).isEqualTo(bob.toString());
        assertThat(reviewer.get("display_name").asString()).isEqualTo("Bob");
        assertThat(reviewer.get("role").asString()).isEqualTo("REVIEWER");
        assertThat(body.get("decisions").get(0).get("reviewer_email").asString())
                .isEqualTo("bob@example.com");
        var reviewProgress = body.get("review_progress");
        assertThat(reviewProgress.get("current_stage").asInt()).isEqualTo(1);
        assertThat(reviewProgress.get("required_approvals").asInt()).isEqualTo(2);
        var stage = reviewProgress.get("stages").get(0);
        assertThat(stage.get("approvals_granted").asInt()).isEqualTo(1);
        assertThat(stage.get("state").asString()).isEqualTo("CURRENT");
        var pending = stage.get("pending_approvers");
        assertThat(pending.get(0).get("user").get("email").asString()).isEqualTo("carol@example.com");
        assertThat(pending.get(0).get("user").get("role").asString()).isEqualTo("ADMIN");
        assertThat(pending.get(0).has("role")).isFalse();
        assertThat(pending.get(1).get("role").asString()).isEqualTo("REVIEWER");
        assertThat(pending.get(1).has("user")).isFalse();
    }

    @Test
    void getOmitsTheReviewProgressAndTheReviewerOfAUserWhoIsGone() {
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(
                        JsonInclude.Include.NON_NULL))
                .build();
        when(requestService.get(requestId, orgId, userId, Set.of())).thenReturn(view(List.of(
                new DeploymentReviewDecisionView(UUID.randomUUID(), UUID.randomUUID(), null, null,
                        DecisionType.APPROVED, null, 1, Instant.parse("2026-08-21T18:00:00Z")))));

        var body = mapper.readTree(mapper.writeValueAsString(controller.get(requestId, auth(false))));

        assertThat(body.has("review_progress")).isFalse();
        assertThat(body.get("decisions").get(0).has("reviewer")).isFalse();
    }

    @Test
    void verificationSamplesMapsTheServiceListWithTheCallerContext() {
        var sample = new DeploymentVerificationSampleView(UUID.randomUUID(), requestId, "health",
                VerificationCheckKind.HTTP_HEALTH, Instant.parse("2026-08-24T12:00:00Z"), false,
                "503", "expected status 200, got 503", VerificationSampleSource.JOB, null);
        when(requestService.listVerificationSamples(requestId, orgId, userId, Set.of()))
                .thenReturn(List.of(sample));

        var response = controller.verificationSamples(requestId, auth(false));

        assertThat(response).singleElement().satisfies(r -> {
            assertThat(r.checkName()).isEqualTo("health");
            assertThat(r.passed()).isFalse();
            assertThat(r.observedValue()).isEqualTo("503");
        });
    }

    @Test
    void verificationSamplesPropagatesTheServicesNotFound() {
        when(requestService.listVerificationSamples(any(), any(), any(), any()))
                .thenThrow(new DeploymentRequestNotFoundException(requestId));

        assertThatThrownBy(() -> controller.verificationSamples(requestId, auth(false)))
                .isInstanceOf(DeploymentRequestNotFoundException.class);
    }

    @Test
    void getPublishesTheCallersOwnReviewEligibilityResolvedFromTheCallerContext() {
        when(requestService.get(eq(requestId), any(), any(), any())).thenReturn(view());
        when(reviewService.canReview(eq(requestId), any())).thenReturn(true);

        var response = controller.get(requestId, auth(Set.of(Permission.DEPLOYMENT_REVIEW)));

        assertThat(response.canReview()).isTrue();
        var captor = ArgumentCaptor.forClass(DeploymentReviewService.ReviewerContext.class);
        verify(reviewService).canReview(eq(requestId), captor.capture());
        assertThat(captor.getValue().userId()).isEqualTo(userId);
        assertThat(captor.getValue().organizationId()).isEqualTo(orgId);
        assertThat(captor.getValue().roleName()).isEqualTo("ANALYST");
        assertThat(captor.getValue().permissions()).containsExactly(Permission.DEPLOYMENT_REVIEW);
    }

    @Test
    void theListAndTriggerPathsNeverAskAboutReviewEligibility() {
        when(requestService.list(any(), any()))
                .thenReturn(new PageResponse<>(List.of(view()), 0, 20, 1, 1));
        when(requestService.submit(any()))
                .thenReturn(new DeploymentRequestSubmissionResult(view(), false));

        var listed = controller.list(null, null, null, null, null, null, null, null, auth(false),
                Pageable.ofSize(20));
        var submitted = controller.submit(submitBody(), auth(false),
                new RequestAuditContext(null, null));

        assertThat(listed.content()).singleElement()
                .extracting(DeploymentRequestResponse::canReview).isEqualTo(false);
        assertThat(submitted.getBody()).isNotNull();
        assertThat(submitted.getBody().canReview()).isFalse();
        verify(reviewService, never()).canReview(any(), any());
    }

    @Test
    void cancelDelegatesToTheServiceAndAuditsWithCallerIpAndUserAgent() {
        controller.cancel(requestId, auth(false), new RequestAuditContext("10.0.0.9", "cli/1.0"));

        verify(requestService).cancel(requestId, orgId, userId);
        verify(auditWriter).record(eq(AuditAction.DEPLOYMENT_CANCELLED),
                eq(AuditResourceType.DEPLOYMENT_REQUEST), eq(requestId), eq(orgId), eq(userId),
                any(), eq("10.0.0.9"), eq("cli/1.0"));
    }

    @Test
    void cancelDoesNotAuditWhenTheServiceRejectsIt() {
        org.mockito.Mockito.doThrow(new com.bablsoft.accessflow.deploygov.api
                .DeploymentRequestPermissionException("not the submitter"))
                .when(requestService).cancel(requestId, orgId, userId);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.cancel(requestId,
                auth(false), new RequestAuditContext("10.0.0.9", "cli/1.0")))
                .isInstanceOf(com.bablsoft.accessflow.deploygov.api
                        .DeploymentRequestPermissionException.class);
        verify(auditWriter, never()).record(any(), any(), any(), any(), any(), any(), any(), any());
    }

    private SubmitDeploymentRequestRequest submitBody() {
        return new SubmitDeploymentRequestRequest(pipelineId, "production", "2.4.1", "abc123",
                null, null, "run-1", Map.of("changelog", "fix"), "ship it", null, null, null);
    }

    private DeploymentRequestView view() {
        return view(List.of());
    }

    private DeploymentRequestView view(List<DeploymentReviewDecisionView> decisions) {
        return view(decisions, null);
    }

    private DeploymentRequestView view(List<DeploymentReviewDecisionView> decisions,
                                       DeploymentReviewProgressView reviewProgress) {
        return new DeploymentRequestView(requestId, pipelineId, "payments-api",
                PipelineProvider.GITHUB_ACTIONS, UUID.randomUUID(), "production", userId,
                "ci@example.com", "2.4.1", "abc123", null, null, "run-1", Map.of(),
                QueryStatus.PENDING_REVIEW, SubmissionReason.USER_SUBMITTED, "ship it",
                UUID.randomUUID(), RiskLevel.HIGH, 80, "schema migration", 2, null, null, null,
                null, Instant.parse("2026-08-21T17:30:00Z"), decisions, null, null, false, null,
                VerificationStatus.PENDING, null, null, null, null, reviewProgress);
    }

    private Authentication auth(boolean admin) {
        return auth(admin ? Set.of(Permission.QUERY_ADMIN) : Set.of());
    }

    private Authentication auth(Set<Permission> permissions) {
        var claims = new JwtClaims(userId, "ci@example.com", UserRoleType.ANALYST, UUID.randomUUID(),
                "ANALYST", permissions, orgId, false);
        var authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(claims);
        return authentication;
    }

    @Test
    void nudgePassesTheCallerContextAndLeavesTheAuditRowToTheService() {
        controller.nudge(requestId, auth(false), new RequestAuditContext("10.0.0.9", "cli/1.0"));

        verify(requestService).nudge(new DeploymentRequestService.NudgeCommand(requestId, orgId, userId,
                Set.of(), "10.0.0.9", "cli/1.0"));
        org.mockito.Mockito.verifyNoInteractions(auditWriter);
    }
}
