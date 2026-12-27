package com.bablsoft.accessflow.realtime.internal;

import com.bablsoft.accessflow.EventListenerDeclarations;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.events.AccessRequestStatusChangedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestSubmittedEvent;
import com.bablsoft.accessflow.core.events.AnomalyDetectedEvent;
import com.bablsoft.accessflow.workflow.events.CommentChangeType;
import com.bablsoft.accessflow.workflow.events.QueryCommentChangedEvent;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.DelegationScopeKind;
import com.bablsoft.accessflow.core.api.ReviewDelegationLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.ApprovalPredictionCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryStatusChangedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentStatusChangedEvent;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupItemExecutedEvent;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupStatusChangedEvent;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionStatus;
import com.bablsoft.accessflow.schemachange.events.SchemaChangePromotionStatusChangedEvent;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.api.UserNotificationLookupService;
import com.bablsoft.accessflow.notifications.api.UserNotificationView;
import com.bablsoft.accessflow.notifications.events.UserNotificationCreatedEvent;
import com.bablsoft.accessflow.realtime.internal.ws.QueryWatchRegistry;
import com.bablsoft.accessflow.realtime.internal.ws.QueryWatchRegistry.Watcher;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.events.ReviewDecisionMadeEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RealtimeEventDispatcherTest {

    @Mock SessionRegistry sessionRegistry;
    @Mock QueryRequestLookupService queryRequestLookupService;
    @Mock ReviewPlanLookupService reviewPlanLookupService;
    @Mock UserQueryService userQueryService;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock AiAnalysisLookupService aiAnalysisLookupService;
    @Mock UserNotificationLookupService userNotificationLookupService;
    @Mock AccessRequestLookupService accessRequestLookupService;
    @Mock AttestationCampaignLookupService attestationCampaignLookupService;
    @Mock ReviewDelegationLookupService reviewDelegationLookupService;
    @Mock QueryWatchRegistry queryWatchRegistry;
    @Mock com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService rolePermissionHolderLookupService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.parse("2026-05-07T10:00:00Z"),
            ZoneOffset.UTC);

    private RealtimeEventDispatcher dispatcher;

    private final UUID queryId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID reviewerId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        dispatcher = new RealtimeEventDispatcher(sessionRegistry, objectMapper,
                queryRequestLookupService, reviewPlanLookupService, userQueryService,
                datasourceAdminService, aiAnalysisLookupService, userNotificationLookupService,
                accessRequestLookupService, attestationCampaignLookupService,
                reviewDelegationLookupService, queryWatchRegistry, rolePermissionHolderLookupService,
                clock);
    }

    @Test
    void onQueryStatusChangedSendsEnvelopeToSubmitter() throws Exception {
        var event = new QueryStatusChangedEvent(queryId, submitterId,
                QueryStatus.PENDING_AI, QueryStatus.PENDING_REVIEW);

        dispatcher.onQueryStatusChanged(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("query.status_changed");
        assertThat(envelope.get("timestamp").asString()).isEqualTo("2026-05-07T10:00:00Z");
        var data = envelope.get("data");
        assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(data.get("old_status").asString()).isEqualTo("PENDING_AI");
        assertThat(data.get("new_status").asString()).isEqualTo("PENDING_REVIEW");
        assertThat(subjectOf(submitterId)).isEqualTo(NetworkZoneSubject.query(queryId));
    }

    @Test
    void onDeploymentStatusChangedSendsEnvelopeToSubmitter() throws Exception {
        var deploymentRequestId = UUID.randomUUID();
        dispatcher.onDeploymentStatusChanged(new DeploymentStatusChangedEvent(deploymentRequestId,
                submitterId, QueryStatus.PENDING_REVIEW, QueryStatus.APPROVED));

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("deployment.status_changed");
        assertThat(envelope.get("timestamp").asString()).isEqualTo("2026-05-07T10:00:00Z");
        var data = envelope.get("data");
        assertThat(data.get("deployment_request_id").asString()).isEqualTo(deploymentRequestId.toString());
        assertThat(subjectOf(submitterId)).isNull();
        assertThat(data.get("old_status").asString()).isEqualTo("PENDING_REVIEW");
        assertThat(data.get("new_status").asString()).isEqualTo("APPROVED");
    }

    @Test
    void onRequestGroupStatusChangedSendsEnvelopeToSubmitter() throws Exception {
        var groupId = UUID.randomUUID();
        dispatcher.onRequestGroupStatusChanged(new RequestGroupStatusChangedEvent(groupId, submitterId,
                RequestGroupStatus.PENDING_REVIEW, RequestGroupStatus.APPROVED));

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("request_group.status_changed");
        assertThat(subjectOf(submitterId)).isEqualTo(NetworkZoneSubject.requestGroup(groupId));
        var data = envelope.get("data");
        assertThat(data.get("request_group_id").asString()).isEqualTo(groupId.toString());
        assertThat(data.get("old_status").asString()).isEqualTo("PENDING_REVIEW");
        assertThat(data.get("new_status").asString()).isEqualTo("APPROVED");
    }

    @Test
    void onSchemaChangePromotionStatusChangedSendsEnvelopeToThePromoter() throws Exception {
        var promotionId = UUID.randomUUID();
        var changeSetId = UUID.randomUUID();
        var environmentId = UUID.randomUUID();
        dispatcher.onSchemaChangePromotionStatusChanged(new SchemaChangePromotionStatusChangedEvent(promotionId,
                changeSetId, environmentId, UUID.randomUUID(), submitterId,
                SchemaChangePromotionStatus.IN_REVIEW, SchemaChangePromotionStatus.APPROVED));

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("schema_change_promotion.status_changed");
        assertThat(subjectOf(submitterId)).isEqualTo(NetworkZoneSubject.schemaChangePromotion(promotionId));
        var data = envelope.get("data");
        assertThat(data.get("promotion_id").asString()).isEqualTo(promotionId.toString());
        assertThat(data.get("change_set_id").asString()).isEqualTo(changeSetId.toString());
        assertThat(data.get("environment_id").asString()).isEqualTo(environmentId.toString());
        assertThat(data.get("old_status").asString()).isEqualTo("IN_REVIEW");
        assertThat(data.get("new_status").asString()).isEqualTo("APPROVED");
    }

    @Test
    void aSubmittedPromotionCarriesANullOldStatus() throws Exception {
        dispatcher.onSchemaChangePromotionStatusChanged(new SchemaChangePromotionStatusChangedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), submitterId,
                null, SchemaChangePromotionStatus.PENDING));

        var data = captureEnvelope(submitterId).get("data");
        assertThat(data.get("old_status").isNull()).isTrue();
        assertThat(data.get("new_status").asString()).isEqualTo("PENDING");
    }

    @Test
    void aPromotionWithoutAPromoterIsNotPushed() {
        dispatcher.onSchemaChangePromotionStatusChanged(new SchemaChangePromotionStatusChangedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null,
                SchemaChangePromotionStatus.APPROVED, SchemaChangePromotionStatus.APPLIED));

        org.mockito.Mockito.verifyNoInteractions(sessionRegistry);
    }

    @Test
    void onRequestGroupItemExecutedSendsStepProgressToSubmitter() throws Exception {
        var groupId = UUID.randomUUID();
        var itemId = UUID.randomUUID();
        dispatcher.onRequestGroupItemExecuted(new RequestGroupItemExecutedEvent(groupId, itemId,
                submitterId, 2, RequestGroupItemStatus.EXECUTED));

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("request_group.item_executed");
        var data = envelope.get("data");
        assertThat(data.get("item_id").asString()).isEqualTo(itemId.toString());
        assertThat(data.get("sequence_order").asInt()).isEqualTo(2);
        assertThat(data.get("status").asString()).isEqualTo("EXECUTED");
    }

    @Test
    void onQueryExecutedSendsRowsAffectedAndDuration() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        var event = new QueryExecutedEvent(queryId, 42L, 1234L, QueryStatus.EXECUTED);

        dispatcher.onQueryExecuted(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("query.executed");
        assertThat(subjectOf(submitterId)).isEqualTo(NetworkZoneSubject.query(queryId));
        var data = envelope.get("data");
        assertThat(data.get("rows_affected").asLong()).isEqualTo(42L);
        assertThat(data.get("duration_ms").asLong()).isEqualTo(1234L);
    }

    @Test
    void onQueryExecutedRendersRowsAffectedAsNullWhenAbsent() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        var event = new QueryExecutedEvent(queryId, null, 50L, QueryStatus.FAILED);

        dispatcher.onQueryExecuted(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("data").get("rows_affected").isNull()).isTrue();
    }

    @Test
    void onQueryExecutedSilentlySkipsWhenSnapshotMissing() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        dispatcher.onQueryExecuted(new QueryExecutedEvent(queryId, null, 0L, QueryStatus.FAILED));

        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void onAiAnalysisCompletedIncludesRiskScore() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(new AiAnalysisSummaryView(
                        UUID.randomUUID(), queryId, RiskLevel.MEDIUM, 55, "ok",
                        false, null)));
        var event = new AiAnalysisCompletedEvent(queryId, UUID.randomUUID(), RiskLevel.MEDIUM);

        dispatcher.onAiAnalysisCompleted(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("ai.analysis_complete");
        assertThat(subjectOf(submitterId)).isEqualTo(NetworkZoneSubject.query(queryId));
        assertThat(envelope.get("data").get("risk_level").asString()).isEqualTo("MEDIUM");
        assertThat(envelope.get("data").get("risk_score").asInt()).isEqualTo(55);
    }

    @Test
    void onQueryReadyForReviewFanoutToEligibleReviewers() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(reviewerId)));
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "rev@example.com")));
        when(userQueryService.findById(submitterId))
                .thenReturn(Optional.of(activeUser(submitterId, "sub@example.com")));
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasourceView("orders-prod"));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.of(new AiAnalysisSummaryView(
                        UUID.randomUUID(), queryId, RiskLevel.HIGH, 80, "danger",
                        false, null)));

        dispatcher.onQueryReadyForReview(new QueryReadyForReviewEvent(queryId));

        var envelope = captureEnvelope(reviewerId);
        assertThat(subjectOf(reviewerId)).isEqualTo(NetworkZoneSubject.query(queryId));
        assertThat(envelope.get("event").asString()).isEqualTo("review.new_request");
        var data = envelope.get("data");
        assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(data.get("risk_level").asString()).isEqualTo("HIGH");
        assertThat(data.get("submitter").asString()).isEqualTo("sub@example.com");
        assertThat(data.get("datasource").asString()).isEqualTo("orders-prod");
    }

    @Test
    void onQueryReadyForReviewOnAPlanlessDatasourceGoesToActiveOverrideHoldersWhoCanReview()
            throws Exception {
        // #1517: no approver rules, so the push goes to whoever can decide — holders of both
        // QUERY_REVIEW and REVIEW_OVERRIDE — never the submitter.
        var admin = UUID.randomUUID();
        var overrideOnly = UUID.randomUUID();
        var inactiveAdmin = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                com.bablsoft.accessflow.core.api.Permission.QUERY_REVIEW))
                .thenReturn(List.of(admin, inactiveAdmin, submitterId));
        when(rolePermissionHolderLookupService.findUserIdsWithPermission(organizationId,
                com.bablsoft.accessflow.core.api.Permission.REVIEW_OVERRIDE))
                .thenReturn(List.of(admin, overrideOnly, inactiveAdmin, submitterId));
        when(userQueryService.findByIds(List.of(admin, inactiveAdmin))).thenReturn(List.of(
                activeUser(admin, "admin@example.com"),
                new UserView(inactiveAdmin, "gone@example.com", "Gone", UserRoleType.ADMIN,
                        organizationId, false, AuthProviderType.LOCAL, null, Instant.now(), null,
                        false, Instant.now())));
        when(userQueryService.findById(submitterId))
                .thenReturn(Optional.of(activeUser(submitterId, "sub@example.com")));
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasourceView("orders"));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId)).thenReturn(Optional.empty());

        dispatcher.onQueryReadyForReview(new QueryReadyForReviewEvent(queryId));

        captureEnvelope(admin);
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(overrideOnly),
                org.mockito.ArgumentMatchers.anyString());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(overrideOnly),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(inactiveAdmin),
                org.mockito.ArgumentMatchers.anyString());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(inactiveAdmin),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onQueryReadyForReviewSkipsWhenSubmitterIsTheOnlyApprover() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(submitterId)));
        when(userQueryService.findById(submitterId))
                .thenReturn(Optional.of(activeUser(submitterId, "self@example.com")));
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasourceView("orders"));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId))
                .thenReturn(Optional.empty());

        dispatcher.onQueryReadyForReview(new QueryReadyForReviewEvent(queryId));

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString());

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onReviewDecisionMadeSendsEnvelopeToSubmitter() throws Exception {
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "alice@example.com")));
        var event = new ReviewDecisionMadeEvent(queryId, submitterId, reviewerId,
                DecisionType.APPROVED, "looks good");

        dispatcher.onReviewDecisionMade(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("event").asString()).isEqualTo("review.decision_made");
        var data = envelope.get("data");
        assertThat(data.get("decision").asString()).isEqualTo("APPROVED");
        assertThat(data.get("reviewer").asString()).isEqualTo("alice@example.com");
        assertThat(data.get("comment").asString()).isEqualTo("looks good");
    }

    @Test
    void onReviewDecisionMadeAlsoReachesPlanReviewersOfEveryStage() throws Exception {
        var laterStageReviewer = UUID.randomUUID();
        var roleMember = UUID.randomUUID();
        var inactive = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false, 2,
                        List.of(new ApproverRule(reviewerId, null, 1),
                                new ApproverRule(inactive, null, 1),
                                new ApproverRule(laterStageReviewer, null, 2),
                                new ApproverRule(null, "ADMIN", 2)),
                        List.of())));
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "rev@example.com")));
        when(userQueryService.findById(laterStageReviewer))
                .thenReturn(Optional.of(activeUser(laterStageReviewer, "late@example.com")));
        when(userQueryService.findById(inactive)).thenReturn(Optional.of(
                new UserView(inactive, "gone@example.com", "Gone", UserRoleType.REVIEWER,
                        organizationId, false, AuthProviderType.LOCAL, null, Instant.now(), null,
                        false, Instant.now())));
        when(userQueryService.findByOrganizationAndRoleName(organizationId, "ADMIN"))
                .thenReturn(List.of(activeUser(roleMember, "admin@example.com"),
                        activeUser(submitterId, "sub@example.com")));

        dispatcher.onReviewDecisionMade(new ReviewDecisionMadeEvent(queryId, submitterId,
                reviewerId, DecisionType.APPROVED, "private note"));

        // Plan reviewers get a bare refetch trigger: being named by a plan is not the right to
        // read the query, so who decided and the comment stay with the submitter.
        for (var recipient : List.of(reviewerId, laterStageReviewer, roleMember)) {
            var data = captureEnvelope(recipient).get("data");
            assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
            assertThat(data.get("decision").asString()).isEqualTo("APPROVED");
            assertThat(data.has("comment")).isFalse();
            assertThat(data.has("reviewer")).isFalse();
        }
        var submitterData = captureEnvelope(submitterId).get("data");
        assertThat(submitterData.get("comment").asString()).isEqualTo("private note");
        assertThat(submitterData.get("reviewer").asString()).isEqualTo("rev@example.com");
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(inactive),
                org.mockito.ArgumentMatchers.anyString());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(inactive),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onReviewDecisionMadeReachesDelegatesAndWatchersWithTheBareTrigger() throws Exception {
        var delegate = UUID.randomUUID();
        var watcher = UUID.randomUUID();
        var watcherSession = mock(WebSocketSession.class);
        var reviewerTab = mock(WebSocketSession.class);
        var submitterTab = mock(WebSocketSession.class);
        stubPlanWithReviewer();
        when(reviewDelegationLookupService.findActiveDelegateIds(organizationId, Set.of(reviewerId),
                DelegationScopeKind.DATASOURCE, datasourceId))
                .thenReturn(Set.of(delegate, submitterId));
        var deactivated = UUID.randomUUID();
        var deactivatedSession = mock(WebSocketSession.class);
        when(queryWatchRegistry.watchers(queryId)).thenReturn(List.of(
                new Watcher(watcher, watcherSession),
                new Watcher(reviewerId, reviewerTab),
                new Watcher(submitterId, submitterTab),
                new Watcher(deactivated, deactivatedSession)));
        when(userQueryService.findById(watcher))
                .thenReturn(Optional.of(activeUser(watcher, "viewer@example.com")));
        when(userQueryService.findById(deactivated)).thenReturn(Optional.of(
                new UserView(deactivated, "gone@example.com", "Gone", UserRoleType.REVIEWER,
                        organizationId, false, AuthProviderType.LOCAL, null, Instant.now(), null,
                        false, Instant.now())));

        dispatcher.onReviewDecisionMade(new ReviewDecisionMadeEvent(queryId, submitterId,
                reviewerId, DecisionType.REJECTED, "private note"));

        var delegateData = captureEnvelope(delegate).get("data");
        assertThat(delegateData.get("decision").asString()).isEqualTo("REJECTED");
        assertThat(delegateData.has("comment")).isFalse();
        assertThat(delegateData.has("reviewer")).isFalse();
        var captor = ArgumentCaptor.forClass(String.class);
        verify(sessionRegistry).sendToSession(eq(watcher), eq(watcherSession), captor.capture(),
                eq(NetworkZoneSubject.query(queryId)));
        var watcherData = objectMapper.readTree(captor.getValue()).get("data");
        assertThat(watcherData.get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(watcherData.has("comment")).isFalse();
        assertThat(watcherData.has("reviewer")).isFalse();
        // Already reached by user id: no second copy through their watch, and the submitter —
        // even when named as someone's delegate — gets the one full payload.
        verify(sessionRegistry, never()).sendToSession(eq(reviewerId), any(), anyString(), any());
        verify(sessionRegistry, never()).sendToSession(eq(submitterId), any(), anyString(), any());
        // Deactivated since they started watching.
        verify(sessionRegistry, never()).sendToSession(eq(deactivated), any(), anyString(), any());
        assertThat(captureEnvelope(submitterId).get("data").get("comment").asString())
                .isEqualTo("private note");
    }

    @Test
    void onReviewDecisionMadeStillReachesTheSubmitterWhenTheAudienceLookupFails() throws Exception {
        when(queryRequestLookupService.findById(queryId))
                .thenThrow(new IllegalStateException("db down"));

        dispatcher.onReviewDecisionMade(new ReviewDecisionMadeEvent(queryId, submitterId,
                reviewerId, DecisionType.APPROVED, "note"));

        assertThat(captureEnvelope(submitterId).get("data").get("comment").asString())
                .isEqualTo("note");
    }

    @Test
    void onQueryStatusChangedReachesTheQueueAudienceOnlyAroundPendingReview() throws Exception {
        var delegate = UUID.randomUUID();
        stubPlanWithReviewer();
        when(reviewDelegationLookupService.findActiveDelegateIds(organizationId, Set.of(reviewerId),
                DelegationScopeKind.DATASOURCE, datasourceId)).thenReturn(Set.of(delegate));

        dispatcher.onQueryStatusChanged(new QueryStatusChangedEvent(queryId, submitterId,
                QueryStatus.PENDING_REVIEW, QueryStatus.CANCELLED));

        for (var recipient : List.of(submitterId, reviewerId, delegate)) {
            var data = captureEnvelope(recipient).get("data");
            assertThat(data.get("old_status").asString()).isEqualTo("PENDING_REVIEW");
            assertThat(data.get("new_status").asString()).isEqualTo("CANCELLED");
            assertThat(data.size()).isEqualTo(3);
        }
    }

    @Test
    void onQueryStatusChangedAwayFromReviewGoesToTheSubmitterAndWatchersOnly() throws Exception {
        var watcher = UUID.randomUUID();
        var watcherSession = mock(WebSocketSession.class);
        var submitterTab = mock(WebSocketSession.class);
        when(queryWatchRegistry.watchers(queryId)).thenReturn(List.of(
                new Watcher(watcher, watcherSession), new Watcher(submitterId, submitterTab)));
        when(userQueryService.findById(watcher))
                .thenReturn(Optional.of(activeUser(watcher, "viewer@example.com")));

        dispatcher.onQueryStatusChanged(new QueryStatusChangedEvent(queryId, submitterId,
                QueryStatus.APPROVED, QueryStatus.EXECUTED));

        captureEnvelope(submitterId);
        var captor = ArgumentCaptor.forClass(String.class);
        verify(sessionRegistry).sendToSession(eq(watcher), eq(watcherSession), captor.capture(),
                eq(NetworkZoneSubject.query(queryId)));
        assertThat(objectMapper.readTree(captor.getValue()).get("data").get("new_status").asString())
                .isEqualTo("EXECUTED");
        verify(sessionRegistry, never()).sendToSession(eq(submitterId), any(), anyString(), any());
        verifyNoInteractions(queryRequestLookupService, reviewDelegationLookupService);
    }

    @Test
    void onReviewDecisionMadeRendersNullCommentAsJsonNull() throws Exception {
        var event = new ReviewDecisionMadeEvent(queryId, submitterId, reviewerId,
                DecisionType.REQUESTED_CHANGES, null);

        dispatcher.onReviewDecisionMade(event);

        var envelope = captureEnvelope(submitterId);
        assertThat(envelope.get("data").get("comment").isNull()).isTrue();
    }

    @Test
    void onUserNotificationCreatedPushesEnvelopeToRecipient() throws Exception {
        var notificationId = UUID.randomUUID();
        var recipientId = UUID.randomUUID();
        when(userNotificationLookupService.findById(notificationId))
                .thenReturn(Optional.of(new UserNotificationView(
                        notificationId, recipientId, organizationId,
                        NotificationEventType.QUERY_APPROVED, queryId, null, null,
                        "{\"datasource\":\"prod\"}", false,
                        Instant.parse("2026-05-08T09:00:00Z"), null)));

        dispatcher.onUserNotificationCreated(
                new UserNotificationCreatedEvent(notificationId, recipientId));

        var envelope = captureEnvelope(recipientId);
        assertThat(envelope.get("event").asString()).isEqualTo("notification.created");
        var data = envelope.get("data");
        assertThat(data.get("notification_id").asString()).isEqualTo(notificationId.toString());
        assertThat(data.get("event_type").asString()).isEqualTo("QUERY_APPROVED");
        assertThat(data.get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(data.get("created_at").asString()).isEqualTo("2026-05-08T09:00:00Z");
    }

    @Test
    void accessRequestPushesAreScopedToTheAccessRequest() throws Exception {
        var accessRequestId = UUID.randomUUID();
        var requesterId = UUID.randomUUID();
        when(accessRequestLookupService.findReviewerRecipients(accessRequestId)).thenReturn(Set.of(reviewerId));

        dispatcher.onAccessRequestSubmitted(new AccessRequestSubmittedEvent(accessRequestId, requesterId));
        dispatcher.onAccessRequestStatusChanged(new AccessRequestStatusChangedEvent(accessRequestId, requesterId,
                AccessGrantStatus.PENDING, AccessGrantStatus.APPROVED));

        assertThat(captureEnvelope(reviewerId).get("event").asString()).isEqualTo("access_request.created");
        assertThat(subjectOf(reviewerId)).isEqualTo(NetworkZoneSubject.accessRequest(accessRequestId));
        assertThat(captureEnvelope(requesterId).get("event").asString())
                .isEqualTo("access_request.status_changed");
        assertThat(subjectOf(requesterId)).isEqualTo(NetworkZoneSubject.accessRequest(accessRequestId));
    }

    @Test
    void anAccessRequestWithoutReviewersPushesNothing() {
        var accessRequestId = UUID.randomUUID();
        when(accessRequestLookupService.findReviewerRecipients(accessRequestId)).thenReturn(Set.of());

        dispatcher.onAccessRequestSubmitted(new AccessRequestSubmittedEvent(accessRequestId, UUID.randomUUID()));

        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void aCommentChangeIsScopedToTheQuery() throws Exception {
        dispatcher.onQueryCommentChanged(new QueryCommentChangedEvent(queryId, UUID.randomUUID(),
                CommentChangeType.ADDED, submitterId, Set.of(reviewerId)));

        assertThat(captureEnvelope(reviewerId).get("event").asString()).isEqualTo("collab.comment");
        assertThat(subjectOf(reviewerId)).isEqualTo(NetworkZoneSubject.query(queryId));
    }

    @Test
    void anAnomalyGoesToAdminsAndTheSubjectUnscoped() throws Exception {
        var admin = UUID.randomUUID();
        when(userQueryService.findByOrganizationAndRole(organizationId, UserRoleType.ADMIN))
                .thenReturn(List.of(activeUser(admin, "admin@example.com")));

        dispatcher.onAnomalyDetected(new AnomalyDetectedEvent(UUID.randomUUID(), organizationId, submitterId,
                datasourceId, "rows", 3.5));

        assertThat(captureEnvelope(admin).get("event").asString()).isEqualTo("anomaly.detected");
        assertThat(subjectOf(admin)).isNull();
        assertThat(subjectOf(submitterId)).isNull();
    }

    /**
     * The detection pass publishes with no transaction, so the handler must not be a plain
     * after-commit listener — that kind never runs for such an event.
     */
    @Test
    void theAnomalyHandlerRunsAsynchronouslyAndFallsBackOffTransaction() throws Exception {
        var method = RealtimeEventDispatcher.class
                .getDeclaredMethod("onAnomalyDetected", AnomalyDetectedEvent.class);

        assertThat(method.getAnnotation(Async.class)).isNotNull();
        var listenerAnnotation = method.getAnnotation(TransactionalEventListener.class);
        assertThat(listenerAnnotation.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        assertThat(listenerAnnotation.fallbackExecution()).isTrue();
    }

    /**
     * Each of these events has a publisher that holds no transaction — every execution path, the
     * estimate a submission starts, a group's run and timeout, a bulk decision — so its handler
     * must not be a plain after-commit listener: that kind never runs for such an event.
     */
    @ParameterizedTest
    @ValueSource(strings = {"onQueryExecuted", "onQueryEstimateCompleted", "onQueryEstimateFailed",
            "onRequestGroupStatusChanged", "onRequestGroupItemExecuted", "onReviewDecisionMade"})
    void aHandlerWhoseEventIsPublishedWithoutATransactionFallsBack(String handler) {
        EventListenerDeclarations.assertRunsWithoutAPublisherTransaction(
                RealtimeEventDispatcher.class, handler);
    }

    @Test
    void onUserNotificationCreatedSkipsWhenLookupMisses() {
        var notificationId = UUID.randomUUID();
        var recipientId = UUID.randomUUID();
        when(userNotificationLookupService.findById(notificationId)).thenReturn(Optional.empty());

        dispatcher.onUserNotificationCreated(
                new UserNotificationCreatedEvent(notificationId, recipientId));

        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void onUserNotificationCreatedRendersNullQueryIdAsJsonNull() throws Exception {
        var notificationId = UUID.randomUUID();
        var recipientId = UUID.randomUUID();
        when(userNotificationLookupService.findById(notificationId))
                .thenReturn(Optional.of(new UserNotificationView(
                        notificationId, recipientId, organizationId,
                        NotificationEventType.AI_HIGH_RISK, null, null, null, "{}", false,
                        Instant.parse("2026-05-08T09:00:00Z"), null)));

        dispatcher.onUserNotificationCreated(
                new UserNotificationCreatedEvent(notificationId, recipientId));

        var envelope = captureEnvelope(recipientId);
        assertThat(envelope.get("data").get("query_id").isNull()).isTrue();
    }

    @Test
    void dispatcherSwallowsLookupFailures() {
        // Lookup throws on every event but the dispatcher must still not propagate.
        when(queryRequestLookupService.findById(queryId))
                .thenThrow(new RuntimeException("db down"));

        dispatcher.onQueryExecuted(new QueryExecutedEvent(queryId, 1L, 1L, QueryStatus.EXECUTED));
        // No exception thrown — registry never called because the snapshot lookup failed.
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void onAttestationCampaignOpenedFansOutToRecipients() throws Exception {
        var campaignId = UUID.randomUUID();
        var recipientId = UUID.randomUUID();
        when(attestationCampaignLookupService.findSummary(campaignId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.attestation.api.AttestationCampaignSummary(
                        campaignId, organizationId, "Q3 review",
                        Instant.parse("2026-07-08T00:00:00Z"))));
        when(attestationCampaignLookupService.findRecipientUserIds(campaignId))
                .thenReturn(java.util.Set.of(recipientId));

        dispatcher.onAttestationCampaignOpened(
                new com.bablsoft.accessflow.attestation.events.AttestationCampaignOpenedEvent(
                        campaignId, organizationId));

        var envelope = captureEnvelope(recipientId);
        assertThat(envelope.get("event").asString()).isEqualTo("attestation.campaign_opened");
        var data = envelope.get("data");
        assertThat(data.get("campaign_id").asString()).isEqualTo(campaignId.toString());
        assertThat(data.get("name").asString()).isEqualTo("Q3 review");
    }

    @Test
    void onAttestationCampaignOpenedSkipsWhenCampaignMissing() {
        var campaignId = UUID.randomUUID();
        when(attestationCampaignLookupService.findSummary(campaignId)).thenReturn(Optional.empty());
        dispatcher.onAttestationCampaignOpened(
                new com.bablsoft.accessflow.attestation.events.AttestationCampaignOpenedEvent(
                        campaignId, organizationId));
        verifyNoInteractions(sessionRegistry);
    }

    /**
     * AF-645: the prediction is withheld from the submitter (QueryReadController nulls the block
     * out for them), so pushing them a refetch trigger would only make them refetch nothing.
     */
    @Test
    void onApprovalPredictionCompletedReachesEligibleReviewersButNotTheSubmitter() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(reviewerId)));
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "rev@example.com")));

        dispatcher.onApprovalPredictionCompleted(new ApprovalPredictionCompletedEvent(
                queryId, UUID.randomUUID(), 0.78));

        var reviewerEnvelope = captureEnvelope(reviewerId);
        assertThat(reviewerEnvelope.get("event").asString()).isEqualTo("query.prediction_complete");
        assertThat(reviewerEnvelope.get("data").get("query_id").asString())
                .isEqualTo(queryId.toString());
        assertThat(reviewerEnvelope.get("data").get("probability").asDouble()).isEqualTo(0.78);
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString());
        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(submitterId),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    /** Skipped and failed sentinel rows still notify — the client refetches and renders the reason. */
    @Test
    void onApprovalPredictionCompletedRendersJsonNullForASentinelRow() throws Exception {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(reviewerId)));
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "rev@example.com")));

        dispatcher.onApprovalPredictionCompleted(new ApprovalPredictionCompletedEvent(
                queryId, UUID.randomUUID(), null));

        var envelope = captureEnvelope(reviewerId);
        assertThat(envelope.get("data").get("probability").isNull()).isTrue();
    }

    /**
     * With the submitter removed from the recipient set, a datasource with no review plan has no
     * recipients at all — previously the submitter was the fallback, so nothing covered this.
     */
    @Test
    void onApprovalPredictionCompletedSendsToNobodyWhenTheDatasourceHasNoReviewPlan() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.empty());

        dispatcher.onApprovalPredictionCompleted(new ApprovalPredictionCompletedEvent(
                queryId, UUID.randomUUID(), 0.42));

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString());

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onApprovalPredictionCompletedSkipsWhenQueryIsGone() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());

        dispatcher.onApprovalPredictionCompleted(new ApprovalPredictionCompletedEvent(
                queryId, UUID.randomUUID(), 0.5));

        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void onApprovalPredictionCompletedSwallowsLookupFailures() {
        when(queryRequestLookupService.findById(queryId))
                .thenThrow(new IllegalStateException("db down"));

        dispatcher.onApprovalPredictionCompleted(new ApprovalPredictionCompletedEvent(
                queryId, UUID.randomUUID(), 0.5));

        verifyNoInteractions(sessionRegistry);
    }

    private JsonNode captureEnvelope(UUID userId) throws Exception {
        return objectMapper.readTree((String) sendToUser(userId).getArgument(1));
    }

    /** The zone subject the single push to {@code userId} was scoped to; {@code null} when unscoped. */
    private NetworkZoneSubject subjectOf(UUID userId) {
        var invocation = sendToUser(userId);
        return invocation.getArguments().length == 3 ? (NetworkZoneSubject) invocation.getArgument(2) : null;
    }

    /** The one {@code sendToUser} call, of either overload, addressed to {@code userId}. */
    private org.mockito.invocation.Invocation sendToUser(UUID userId) {
        var calls = org.mockito.Mockito.mockingDetails(sessionRegistry).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("sendToUser"))
                .filter(i -> userId.equals(i.getArgument(0)))
                .toList();
        assertThat(calls).hasSize(1);
        return calls.get(0);
    }

    private void stubPlanWithReviewer() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(reviewerId)));
        when(userQueryService.findById(reviewerId))
                .thenReturn(Optional.of(activeUser(reviewerId, "rev@example.com")));
    }

    private QueryRequestSnapshot snapshot() {
        return new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_REVIEW, null,
                null, null, false);
    }

    private ReviewPlanSnapshot planWithUserApprovers(UUID... approverUserIds) {
        var approvers = java.util.Arrays.stream(approverUserIds)
                .map(uid -> new ApproverRule(uid, null, 1))
                .toList();
        return new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true,
                1, false, 1, approvers, List.of());
    }

    private UserView activeUser(UUID id, String email) {
        return new UserView(id, email, "Display " + email, UserRoleType.REVIEWER,
                organizationId, true, AuthProviderType.LOCAL, null,
                Instant.now(), null, false, Instant.now());
    }

    private DatasourceView datasourceView(String name) {
        return new DatasourceView(datasourceId, organizationId, name, DbType.POSTGRESQL,
                "localhost", 5432, "db", "user", SslMode.DISABLE, 5, 1000,
                false, true, null, true, null, false, null, null, null,
                null, null, true, Instant.now());
    }

    // ------------------------------------------------------------- #1365 stage hand-over push

    @Test
    void onReviewStageAdvancedPushesNewRequestToTheNextStageOnly() throws Exception {
        var stageTwo = UUID.randomUUID();
        var stageThree = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false, 2,
                        List.of(new ApproverRule(reviewerId, null, 1),
                                new ApproverRule(stageTwo, null, 2),
                                new ApproverRule(submitterId, null, 2),
                                new ApproverRule(stageThree, null, 3)),
                        List.of())));
        when(userQueryService.findById(stageTwo))
                .thenReturn(Optional.of(activeUser(stageTwo, "two@example.com")));
        when(userQueryService.findById(submitterId))
                .thenReturn(Optional.of(activeUser(submitterId, "sub@example.com")));
        when(datasourceAdminService.getForAdmin(datasourceId, organizationId))
                .thenReturn(datasourceView("orders-prod"));
        when(aiAnalysisLookupService.findByQueryRequestId(queryId)).thenReturn(Optional.empty());

        dispatcher.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(queryId, 1));

        var envelope = captureEnvelope(stageTwo);
        assertThat(envelope.get("event").asString()).isEqualTo("review.new_request");
        assertThat(envelope.get("data").get("query_id").asString()).isEqualTo(queryId.toString());
        assertThat(envelope.get("data").get("datasource").asString()).isEqualTo("orders-prod");
        for (var other : List.of(reviewerId, stageThree, submitterId)) {
            verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(other),
                    org.mockito.ArgumentMatchers.anyString());
            verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.eq(other),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    void onReviewStageAdvancedSkipsARequestThatLeftReviewOrHasNoLaterStage() {
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.REJECTED, null,
                        null, null, false)));
        dispatcher.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(queryId, 1));

        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(reviewPlanLookupService.findForDatasource(datasourceId))
                .thenReturn(Optional.of(planWithUserApprovers(reviewerId)));
        dispatcher.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(queryId, 1));

        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.empty());
        dispatcher.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(queryId, 1));

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString());

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void onReviewStageAdvancedNeverPushesToTheHumanAServiceAccountSubmittedFor() {
        var principal = UUID.randomUUID();
        when(queryRequestLookupService.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, datasourceId, organizationId, submitterId,
                        "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_REVIEW, null,
                        null, null, false, null, null, null, null, principal)));
        when(reviewPlanLookupService.findForDatasource(datasourceId)).thenReturn(Optional.of(
                new ReviewPlanSnapshot(UUID.randomUUID(), organizationId, true, true, 1, false, 2,
                        List.of(new ApproverRule(reviewerId, null, 1),
                                new ApproverRule(principal, null, 2)),
                        List.of())));
        when(userQueryService.findById(principal))
                .thenReturn(Optional.of(activeUser(principal, "human@example.com")));

        dispatcher.onReviewStageAdvanced(new QueryReviewStageAdvancedEvent(queryId, 1));

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString());

        verify(sessionRegistry, never()).sendToUser(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }
}
