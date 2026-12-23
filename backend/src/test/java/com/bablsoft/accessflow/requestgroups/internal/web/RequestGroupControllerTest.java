package com.bablsoft.accessflow.requestgroups.internal.web;

import static org.mockito.ArgumentMatchers.eq;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewerRef;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewService;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewProgressView;
import com.bablsoft.accessflow.requestgroups.api.GroupReviewDecisionView;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import com.bablsoft.accessflow.apigov.api.ApiFormField;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemView;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupListFilter;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupSubmissionResult;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.UpdateRequestGroupCommand;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.sqlreview.api.SqlReviewFindingRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequestGroupControllerTest {

    private RequestGroupService service;
    private SqlReviewFindingRenderer sqlReviewFindingRenderer;
    private RequestGroupController controller;
    private OnBehalfOfPrincipalService onBehalfOfPrincipalService;

    private final UUID orgId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final RequestAuditContext auditContext = new RequestAuditContext("1.2.3.4", "ua");

    @BeforeEach
    void setUp() {
        service = mock(RequestGroupService.class);
        sqlReviewFindingRenderer = mock(SqlReviewFindingRenderer.class);
        onBehalfOfPrincipalService = mock(OnBehalfOfPrincipalService.class);
        controller = new RequestGroupController(service, sqlReviewFindingRenderer, onBehalfOfPrincipalService);
    }

    private Authentication auth(UserRoleType role) {
        var a = mock(Authentication.class);
        when(a.getPrincipal()).thenReturn(JwtClaims.forSystemRole(userId, "u@acme.test", role, orgId));
        return a;
    }

    private RequestGroupItemView itemView() {
        return new RequestGroupItemView(UUID.randomUUID(), 0, RequestGroupTargetKind.QUERY,
                UUID.randomUUID(), "db", "SELECT 1", QueryType.SELECT, false, null, null, null, null,
                null, Map.of(), Map.of(), null, null, null, List.of(), null,
                null, RiskLevel.LOW, 10, analysisDetail(), RequestGroupItemStatus.PENDING, null,
                false, null, null, null, null, null, null, List.of());
    }

    private QueryDetailView.AiAnalysisDetail analysisDetail() {
        return new QueryDetailView.AiAnalysisDetail(UUID.randomUUID(), RiskLevel.LOW, 10,
                "Reads one row", "[{\"severity\":\"LOW\"}]", null, false, 1L, AiProviderType.OPENAI,
                "gpt-4o", 12, 7, false, null);
    }

    private RequestGroupView view(RequestGroupStatus status) {
        return new RequestGroupView(groupId, orgId, userId, "Dana", "bundle", "desc", status, false,
                null, RiskLevel.LOW, 10, 1, 1, null, null, null, Instant.now(), Instant.now(),
                List.of(itemView()));
    }

    private CreateRequestGroupRequest createBody() {
        var query = new RequestGroupItemRequest(RequestGroupTargetKind.QUERY, UUID.randomUUID(),
                "SELECT 1", false, null, null, null, null, null, null, null, null, null, null, null);
        var api = new RequestGroupItemRequest(RequestGroupTargetKind.API_CALL, null, null, false,
                UUID.randomUUID(), "op", "POST", "/x", Map.of("h", "v"), Map.of("q", "1"),
                RequestGroupItemInput.ApiBodyKind.RAW, "application/json", "{}",
                List.of(new ApiFormField("f", ApiFormField.ApiFormFieldType.TEXT, "v", null, null)), null);
        return new CreateRequestGroupRequest("bundle", "desc", true, List.of(query, api));
    }

    @Test
    void createDelegatesAndMapsToCommand() {
        when(service.createDraft(any())).thenReturn(view(RequestGroupStatus.DRAFT));
        var resp = controller.create(createBody(), auth(UserRoleType.ANALYST));

        assertThat(resp.status()).isEqualTo(RequestGroupStatus.DRAFT);
        assertThat(resp.items()).hasSize(1);
        var captor = ArgumentCaptor.forClass(CreateRequestGroupCommand.class);
        verify(service).createDraft(captor.capture());
        assertThat(captor.getValue().items()).hasSize(2);
        assertThat(captor.getValue().items().get(0).targetKind()).isEqualTo(RequestGroupTargetKind.QUERY);
        assertThat(captor.getValue().items().get(1).targetKind()).isEqualTo(RequestGroupTargetKind.API_CALL);
        assertThat(captor.getValue().items().get(1).formFields()).hasSize(1);
        assertThat(captor.getValue().items().get(1).formFields().get(0).name()).isEqualTo("f");
        assertThat(captor.getValue().items().get(1).formFields().get(0).file()).isFalse();
    }

    @Test
    void listScopesNonAdminToOwnSubmissions() {
        when(service.list(any(), any())).thenReturn(new PageResponse<>(List.of(view(RequestGroupStatus.APPROVED)),
                0, 20, 1, 1));
        var resp = controller.list(auth(UserRoleType.ANALYST), Pageable.ofSize(20),
                RequestGroupStatus.APPROVED, UUID.randomUUID());

        assertThat(resp.content()).hasSize(1);
        var captor = ArgumentCaptor.forClass(RequestGroupListFilter.class);
        verify(service).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(userId);
    }

    @Test
    void listLetsAdminFilterBySubmitter() {
        var other = UUID.randomUUID();
        when(service.list(any(), any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));
        controller.list(auth(UserRoleType.ADMIN), Pageable.ofSize(20), null, other);

        var captor = ArgumentCaptor.forClass(RequestGroupListFilter.class);
        verify(service).list(captor.capture(), any());
        assertThat(captor.getValue().submittedByUserId()).isEqualTo(other);
    }

    @Test
    void getDelegates() {
        var callerCaptor = org.mockito.ArgumentCaptor.forClass(GroupReviewService.ReviewerContext.class);
        when(service.getDetail(eq(groupId), callerCaptor.capture(), eq(false)))
                .thenReturn(view(RequestGroupStatus.PENDING_REVIEW));
        var resp = controller.get(groupId, auth(UserRoleType.ANALYST));
        assertThat(callerCaptor.getValue().userId()).isEqualTo(userId);
        assertThat(callerCaptor.getValue().organizationId()).isEqualTo(orgId);
        assertThat(callerCaptor.getValue().roleName()).isEqualTo("ANALYST");
        assertThat(resp.decisions()).isEmpty();
        assertThat(resp.reviewProgress()).isNull();
        assertThat(resp.status()).isEqualTo(RequestGroupStatus.PENDING_REVIEW);
        var analysis = resp.items().get(0).aiAnalysis();
        assertThat(analysis).isNotNull();
        assertThat(analysis.summary()).isEqualTo("Reads one row");
        assertThat(analysis.issues()).isEqualTo("[{\"severity\":\"LOW\"}]");
        assertThat(analysis.optimizations()).isEqualTo("[]");
    }

    @Test
    void updateMapsToCommand() {
        when(service.updateDraft(any())).thenReturn(view(RequestGroupStatus.DRAFT));
        var body = new UpdateRequestGroupRequest("renamed", null, false,
                List.of(new RequestGroupItemRequest(RequestGroupTargetKind.QUERY, UUID.randomUUID(),
                        "SELECT 2", true, null, null, null, null, null, null, null, null, null, null, null)));
        controller.update(groupId, body, auth(UserRoleType.ANALYST));

        var captor = ArgumentCaptor.forClass(UpdateRequestGroupCommand.class);
        verify(service).updateDraft(captor.capture());
        assertThat(captor.getValue().name()).isEqualTo("renamed");
        assertThat(captor.getValue().items().get(0).transactional()).isTrue();
    }

    @Test
    void deleteDelegates() {
        controller.delete(groupId, auth(UserRoleType.ANALYST));
        verify(service).deleteDraft(groupId, orgId, userId);
    }

    @Test
    void submitMapsCommandAndReturnsFreshView() {
        when(service.submit(any())).thenReturn(new RequestGroupSubmissionResult(groupId,
                RequestGroupStatus.PENDING_AI));
        when(service.get(groupId, orgId, userId, false)).thenReturn(view(RequestGroupStatus.PENDING_AI));
        var body = new SubmitRequestGroupRequest(true, Instant.now());
        controller.submit(groupId, body, auth(UserRoleType.ANALYST), auditContext);

        var captor = ArgumentCaptor.forClass(SubmitRequestGroupCommand.class);
        verify(service).submit(captor.capture());
        assertThat(captor.getValue().breakGlass()).isTrue();
        assertThat(captor.getValue().submittedIp()).isEqualTo("1.2.3.4");
        assertThat(captor.getValue().onBehalfOfUserId()).isNull();
    }

    /** #874: the principal the filter parked is stamped on both the draft and the submission. */
    @Test
    void createAndSubmitStampTheOnBehalfOfPrincipal() {
        var alice = UUID.randomUUID();
        when(onBehalfOfPrincipalService.current()).thenReturn(Optional.of(alice));
        when(service.createDraft(any())).thenReturn(view(RequestGroupStatus.DRAFT));
        when(service.submit(any())).thenReturn(new RequestGroupSubmissionResult(groupId,
                RequestGroupStatus.PENDING_AI));
        when(service.get(groupId, orgId, userId, false)).thenReturn(view(RequestGroupStatus.PENDING_AI));

        controller.create(createBody(), auth(UserRoleType.ANALYST));
        controller.submit(groupId, new SubmitRequestGroupRequest(false, null), auth(UserRoleType.ANALYST),
                auditContext);

        var created = ArgumentCaptor.forClass(CreateRequestGroupCommand.class);
        verify(service).createDraft(created.capture());
        assertThat(created.getValue().onBehalfOfUserId()).isEqualTo(alice);
        var submitted = ArgumentCaptor.forClass(SubmitRequestGroupCommand.class);
        verify(service).submit(submitted.capture());
        assertThat(submitted.getValue().onBehalfOfUserId()).isEqualTo(alice);
    }

    @Test
    void executeDelegates() {
        when(service.execute(groupId, orgId, userId, true)).thenReturn(view(RequestGroupStatus.EXECUTED));
        assertThat(controller.execute(groupId, auth(UserRoleType.ADMIN)).status())
                .isEqualTo(RequestGroupStatus.EXECUTED);
    }

    @Test
    void cancelDelegatesThenReturnsView() {
        when(service.get(groupId, orgId, userId, false)).thenReturn(view(RequestGroupStatus.CANCELLED));
        var resp = controller.cancel(groupId, auth(UserRoleType.ANALYST));
        verify(service).cancel(groupId, orgId, userId);
        assertThat(resp.status()).isEqualTo(RequestGroupStatus.CANCELLED);
    }

    @Test
    void getMapsReviewDecisionsAndProgress() {
        var reviewer = new GroupReviewerRef(UUID.randomUUID(), "rae@acme.test", "Rae", "REVIEWER");
        var delegator = new GroupReviewerRef(UUID.randomUUID(), "del@acme.test", "Del", "ADMIN");
        var decision = new GroupReviewDecisionView(UUID.randomUUID(), reviewer.id(), reviewer,
                delegator, DecisionType.APPROVED, "ok", 1, Instant.now());
        var progress = new GroupReviewProgressView(1, 2, List.of(new GroupReviewProgressView.Stage(1,
                1, GroupReviewProgressView.StageState.CURRENT, List.of(
                        new GroupReviewProgressView.PendingApprover(delegator, null),
                        new GroupReviewProgressView.PendingApprover(null, "REVIEWER")))));
        var base = view(RequestGroupStatus.PENDING_REVIEW);
        var detail = new RequestGroupView(base.id(), base.organizationId(), base.submittedByUserId(),
                base.submittedByDisplayName(), base.name(), base.description(), base.status(),
                base.continueOnError(), base.scheduledFor(), base.aiRiskLevel(), base.aiRiskScore(),
                base.requiredApprovals(), base.currentReviewStage(), base.errorMessage(),
                base.executionStartedAt(), base.executionCompletedAt(), base.createdAt(),
                base.updatedAt(), base.items(), null, List.of(decision), progress);
        when(service.getDetail(eq(groupId), any(), eq(true))).thenReturn(detail);

        var resp = controller.get(groupId, auth(UserRoleType.ADMIN));

        var mapped = resp.decisions().get(0);
        assertThat(mapped.reviewer().displayName()).isEqualTo("Rae");
        assertThat(mapped.reviewer().role()).isEqualTo("REVIEWER");
        assertThat(mapped.onBehalfOf().email()).isEqualTo("del@acme.test");
        assertThat(mapped.decision()).isEqualTo(DecisionType.APPROVED);
        var stage = resp.reviewProgress().stages().get(0);
        assertThat(resp.reviewProgress().requiredApprovals()).isEqualTo(2);
        assertThat(stage.approvalsGranted()).isEqualTo(1);
        assertThat(stage.pendingApprovers().get(0).user().role()).isEqualTo("ADMIN");
        assertThat(stage.pendingApprovers().get(1).user()).isNull();
        assertThat(stage.pendingApprovers().get(1).role()).isEqualTo("REVIEWER");
    }
}
