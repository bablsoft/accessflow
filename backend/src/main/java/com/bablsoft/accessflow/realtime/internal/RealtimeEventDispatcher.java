package com.bablsoft.accessflow.realtime.internal;

import com.bablsoft.accessflow.access.api.AccessRequestLookupService;
import com.bablsoft.accessflow.access.events.AccessRequestStatusChangedEvent;
import com.bablsoft.accessflow.access.events.AccessRequestSubmittedEvent;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignLookupService;
import com.bablsoft.accessflow.attestation.events.AttestationCampaignOpenedEvent;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DelegationScopeKind;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewDelegationLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.events.AiAnalysisCompletedEvent;
import com.bablsoft.accessflow.core.events.ApprovalPredictionCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryEstimateCompletedEvent;
import com.bablsoft.accessflow.core.events.QueryEstimateFailedEvent;
import com.bablsoft.accessflow.core.events.AnomalyDetectedEvent;
import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.core.events.QueryReviewStageAdvancedEvent;
import com.bablsoft.accessflow.core.events.QueryStatusChangedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentStatusChangedEvent;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSubject;
import com.bablsoft.accessflow.notifications.api.UserNotificationLookupService;
import com.bablsoft.accessflow.notifications.events.UserNotificationCreatedEvent;
import com.bablsoft.accessflow.realtime.internal.ws.QueryWatchRegistry;
import com.bablsoft.accessflow.realtime.internal.ws.SessionRegistry;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupItemExecutedEvent;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupStatusChangedEvent;
import com.bablsoft.accessflow.schemachange.events.SchemaChangePromotionStatusChangedEvent;
import com.bablsoft.accessflow.workflow.events.QueryCommentChangedEvent;
import com.bablsoft.accessflow.workflow.events.QueryExecutedEvent;
import com.bablsoft.accessflow.workflow.events.ReviewDecisionMadeEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bridges domain events to the WebSocket fan-out. One listener per source event builds the
 * spec-shaped envelope (see {@code docs/04-api-spec.md}) and pushes it to the targeted users via
 * {@link SessionRegistry}. Each handler swallows its own
 * exceptions so a transient WS or lookup failure never propagates back to the publishing
 * transaction.
 *
 * <p>A handler is an {@link ApplicationModuleListener} only when every publisher of its event holds
 * a transaction: that kind runs after a commit and is silently never called for an event published
 * without one. The handlers of events that have such a publisher are declared
 * {@code @Async @TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)} instead, and
 * their Javadoc names the publisher. They still run after the commit when there is one, and need no
 * transaction of their own: they only read, through lookups that open theirs.
 *
 * <p>A push about a query, request group, access request or schema change promotion
 * names that record as its {@link NetworkZoneSubject}, so it reaches only the sessions whose
 * network zone reaches the record's datasources (#1536). The rest go to every session of the
 * recipient; they are listed as not filtered under docs/07-security.md, Network zones, Not covered.
 */
@Component
@Slf4j
class RealtimeEventDispatcher {

    private final SessionRegistry sessionRegistry;
    private final ObjectMapper objectMapper;
    private final QueryRequestLookupService queryRequestLookupService;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final UserQueryService userQueryService;
    private final DatasourceAdminService datasourceAdminService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final UserNotificationLookupService userNotificationLookupService;
    private final AccessRequestLookupService accessRequestLookupService;
    private final AttestationCampaignLookupService attestationCampaignLookupService;
    private final ReviewDelegationLookupService reviewDelegationLookupService;
    private final QueryWatchRegistry queryWatchRegistry;
    private final RolePermissionHolderLookupService rolePermissionHolderLookupService;
    private final Clock clock;

    @Autowired
    RealtimeEventDispatcher(SessionRegistry sessionRegistry,
                            ObjectMapper objectMapper,
                            QueryRequestLookupService queryRequestLookupService,
                            ReviewPlanLookupService reviewPlanLookupService,
                            UserQueryService userQueryService,
                            DatasourceAdminService datasourceAdminService,
                            AiAnalysisLookupService aiAnalysisLookupService,
                            UserNotificationLookupService userNotificationLookupService,
                            AccessRequestLookupService accessRequestLookupService,
                            AttestationCampaignLookupService attestationCampaignLookupService,
                            ReviewDelegationLookupService reviewDelegationLookupService,
                            QueryWatchRegistry queryWatchRegistry,
                            RolePermissionHolderLookupService rolePermissionHolderLookupService) {
        this(sessionRegistry, objectMapper, queryRequestLookupService, reviewPlanLookupService,
                userQueryService, datasourceAdminService, aiAnalysisLookupService,
                userNotificationLookupService, accessRequestLookupService,
                attestationCampaignLookupService, reviewDelegationLookupService, queryWatchRegistry,
                rolePermissionHolderLookupService, Clock.systemUTC());
    }

    // Package-private constructor for tests that need a fixed clock.
    RealtimeEventDispatcher(SessionRegistry sessionRegistry,
                            ObjectMapper objectMapper,
                            QueryRequestLookupService queryRequestLookupService,
                            ReviewPlanLookupService reviewPlanLookupService,
                            UserQueryService userQueryService,
                            DatasourceAdminService datasourceAdminService,
                            AiAnalysisLookupService aiAnalysisLookupService,
                            UserNotificationLookupService userNotificationLookupService,
                            AccessRequestLookupService accessRequestLookupService,
                            AttestationCampaignLookupService attestationCampaignLookupService,
                            ReviewDelegationLookupService reviewDelegationLookupService,
                            QueryWatchRegistry queryWatchRegistry,
                            RolePermissionHolderLookupService rolePermissionHolderLookupService,
                            Clock clock) {
        this.rolePermissionHolderLookupService = rolePermissionHolderLookupService;
        this.sessionRegistry = sessionRegistry;
        this.objectMapper = objectMapper;
        this.queryRequestLookupService = queryRequestLookupService;
        this.reviewPlanLookupService = reviewPlanLookupService;
        this.userQueryService = userQueryService;
        this.datasourceAdminService = datasourceAdminService;
        this.aiAnalysisLookupService = aiAnalysisLookupService;
        this.userNotificationLookupService = userNotificationLookupService;
        this.accessRequestLookupService = accessRequestLookupService;
        this.attestationCampaignLookupService = attestationCampaignLookupService;
        this.reviewDelegationLookupService = reviewDelegationLookupService;
        this.queryWatchRegistry = queryWatchRegistry;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void onQueryStatusChanged(QueryStatusChangedEvent event) {
        safe("query.status_changed", event.queryRequestId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            data.put("old_status", event.oldStatus().name());
            data.put("new_status", event.newStatus().name());
            var envelope = serialize("query.status_changed", data);
            var subject = NetworkZoneSubject.query(event.queryRequestId());
            sessionRegistry.sendToUser(event.submitterId(), envelope, subject);
            Set<UUID> pushed = new HashSet<>();
            pushed.add(event.submitterId());
            // A review queue changes only when a query enters or leaves PENDING_REVIEW, so only
            // those transitions go to everyone who may hold it in a queue (#1366). Every other
            // transition reaches non-submitters through an open detail page's watch alone.
            if (event.oldStatus() == QueryStatus.PENDING_REVIEW
                    || event.newStatus() == QueryStatus.PENDING_REVIEW) {
                queryRequestLookupService.findById(event.queryRequestId())
                        .map(this::queueAudience)
                        .orElseGet(Set::of)
                        .forEach(userId -> {
                            if (pushed.add(userId)) {
                                sessionRegistry.sendToUser(userId, envelope, subject);
                            }
                        });
            }
            sendToWatchers(event.queryRequestId(), envelope, pushed);
        });
    }

    @ApplicationModuleListener
    void onDeploymentStatusChanged(DeploymentStatusChangedEvent event) {
        safe("deployment.status_changed", event.deploymentRequestId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("deployment_request_id", event.deploymentRequestId().toString());
            data.put("old_status", event.oldStatus().name());
            data.put("new_status", event.newStatus().name());
            sendTo(event.submitterId(), "deployment.status_changed", data);
        });
    }

    /**
     * A group's run ({@code GroupExecutionService}) and its review timeout
     * ({@code RequestGroupStateService.markTimedOut}) change the status with no transaction.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRequestGroupStatusChanged(RequestGroupStatusChangedEvent event) {
        safe("request_group.status_changed", event.requestGroupId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("request_group_id", event.requestGroupId().toString());
            data.put("old_status", event.oldStatus().name());
            data.put("new_status", event.newStatus().name());
            sendTo(event.submitterId(), "request_group.status_changed", data,
                    NetworkZoneSubject.requestGroup(event.requestGroupId()));
        });
    }

    /** #882: the promoter sees their promotion move; {@code old_status} is null on submission. */
    @ApplicationModuleListener
    void onSchemaChangePromotionStatusChanged(SchemaChangePromotionStatusChangedEvent event) {
        if (event.promotedBy() == null) {
            return;
        }
        safe("schema_change_promotion.status_changed", event.promotionId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("promotion_id", event.promotionId().toString());
            data.put("change_set_id", event.changeSetId().toString());
            data.put("environment_id", event.environmentId().toString());
            if (event.oldStatus() == null) {
                data.putNull("old_status");
            } else {
                data.put("old_status", event.oldStatus().name());
            }
            data.put("new_status", event.newStatus().name());
            sendTo(event.promotedBy(), "schema_change_promotion.status_changed", data,
                    NetworkZoneSubject.schemaChangePromotion(event.promotionId()));
        });
    }

    /** {@code GroupExecutionService} runs the members, and publishes this, with no transaction. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRequestGroupItemExecuted(RequestGroupItemExecutedEvent event) {
        safe("request_group.item_executed", event.requestGroupId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("request_group_id", event.requestGroupId().toString());
            data.put("item_id", event.itemId().toString());
            data.put("sequence_order", event.sequenceOrder());
            data.put("status", event.status().name());
            sendTo(event.submitterId(), "request_group.item_executed", data,
                    NetworkZoneSubject.requestGroup(event.requestGroupId()));
        });
    }

    /**
     * {@link QueryExecutedEvent} is published with no transaction on every execution path, after
     * the outcome is committed.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQueryExecuted(QueryExecutedEvent event) {
        safe("query.executed", event.queryRequestId(), () -> {
            var snapshot = queryRequestLookupService.findById(event.queryRequestId()).orElse(null);
            if (snapshot == null) {
                log.debug("query.executed: query {} not found, skipping push",
                        event.queryRequestId());
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            if (event.rowsAffected() != null) {
                data.put("rows_affected", event.rowsAffected());
            } else {
                data.putNull("rows_affected");
            }
            data.put("duration_ms", event.durationMs());
            sendTo(snapshot.submittedByUserId(), "query.executed", data,
                    NetworkZoneSubject.query(event.queryRequestId()));
        });
    }

    @ApplicationModuleListener
    void onAiAnalysisCompleted(AiAnalysisCompletedEvent event) {
        safe("ai.analysis_complete", event.queryRequestId(), () -> {
            var snapshot = queryRequestLookupService.findById(event.queryRequestId()).orElse(null);
            if (snapshot == null) {
                return;
            }
            var ai = aiAnalysisLookupService.findByQueryRequestId(event.queryRequestId())
                    .orElse(null);
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            data.put("risk_level", event.riskLevel().name());
            if (ai != null) {
                data.put("risk_score", ai.riskScore());
            } else {
                data.putNull("risk_score");
            }
            sendTo(snapshot.submittedByUserId(), "ai.analysis_complete", data,
                    NetworkZoneSubject.query(event.queryRequestId()));
        });
    }

    /**
     * The estimate started by a submission ({@code QueryCostEstimateListener}), or by the
     * bytes-scanned cap check at execution, runs with no transaction, so both of its outcomes are
     * published without one.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQueryEstimateCompleted(QueryEstimateCompletedEvent event) {
        sendEstimateComplete(event.queryRequestId(), event.supported());
    }

    /** See {@link #onQueryEstimateCompleted}. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQueryEstimateFailed(QueryEstimateFailedEvent event) {
        sendEstimateComplete(event.queryRequestId(), false);
    }

    private void sendEstimateComplete(java.util.UUID queryRequestId, boolean supported) {
        safe("query.estimate_complete", queryRequestId, () -> {
            var snapshot = queryRequestLookupService.findById(queryRequestId).orElse(null);
            if (snapshot == null) {
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", queryRequestId.toString());
            data.put("supported", supported);
            sendTo(snapshot.submittedByUserId(), "query.estimate_complete", data,
                    NetworkZoneSubject.query(queryRequestId));
        });
    }

    /**
     * The advisory approval-outcome prediction (AF-645) is a reviewer triage signal, so this is the
     * mirror image of the submitter-only estimate event above: it fans out to the reviewers who can
     * act on the query — their queue and detail view are the surfaces that render it — and to
     * nobody else. The submitter is deliberately excluded, matching the gate in
     * {@code QueryReadController}, which withholds the block from them entirely. Like
     * {@code query.estimate_complete} the payload is only a refetch trigger: a {@code null}
     * probability marks the skipped / failed sentinel rows.
     */
    @ApplicationModuleListener
    void onApprovalPredictionCompleted(ApprovalPredictionCompletedEvent event) {
        safe("query.prediction_complete", event.queryRequestId(), () -> {
            var snapshot = queryRequestLookupService.findById(event.queryRequestId()).orElse(null);
            if (snapshot == null) {
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            if (event.probability() != null) {
                data.put("probability", event.probability());
            } else {
                data.putNull("probability");
            }
            var envelope = serialize("query.prediction_complete", data);
            // planReviewers already excludes the submitter, which is exactly the recipient set we
            // want here — no explicit add.
            var subject = NetworkZoneSubject.query(snapshot.id());
            for (var userId : planReviewers(snapshot, true)) {
                sessionRegistry.sendToUser(userId, envelope, subject);
            }
        });
    }

    @ApplicationModuleListener
    void onQueryReadyForReview(QueryReadyForReviewEvent event) {
        safe("review.new_request", event.queryRequestId(), () -> {
            var snapshot = queryRequestLookupService.findById(event.queryRequestId()).orElse(null);
            if (snapshot == null) {
                return;
            }
            pushNewReviewRequest(snapshot, planReviewers(snapshot, true));
        });
    }

    /**
     * #1365: a completed stage puts the request in front of the next stage's reviewers, so they get
     * the same {@code review.new_request} the first stage got at submission. Only a refetch trigger:
     * the review queue itself decides who may act.
     */
    @ApplicationModuleListener
    void onReviewStageAdvanced(QueryReviewStageAdvancedEvent event) {
        safe("review.new_request", event.queryRequestId(), () -> {
            var snapshot = queryRequestLookupService.findById(event.queryRequestId()).orElse(null);
            if (snapshot == null || snapshot.status() != QueryStatus.PENDING_REVIEW) {
                return;
            }
            var reviewers = nextStageReviewers(snapshot, event.completedStage());
            if (!reviewers.isEmpty()) {
                pushNewReviewRequest(snapshot, reviewers);
            }
        });
    }

    private void pushNewReviewRequest(QueryRequestSnapshot snapshot, Set<UUID> reviewers) {
        var datasourceName = lookupDatasourceName(snapshot);
        var submitterEmail = userQueryService.findById(snapshot.submittedByUserId())
                .map(UserView::email)
                .orElse(null);
        var ai = aiAnalysisLookupService.findByQueryRequestId(snapshot.id())
                .orElse(null);
        ObjectNode data = objectMapper.createObjectNode();
        data.put("query_id", snapshot.id().toString());
        if (ai != null) {
            data.put("risk_level", ai.riskLevel().name());
        } else {
            data.putNull("risk_level");
        }
        if (submitterEmail != null) {
            data.put("submitter", submitterEmail);
        } else {
            data.putNull("submitter");
        }
        if (datasourceName != null) {
            data.put("datasource", datasourceName);
        } else {
            data.putNull("datasource");
        }
        var envelope = serialize("review.new_request", data);
        var subject = NetworkZoneSubject.query(snapshot.id());
        for (var reviewerId : reviewers) {
            sessionRegistry.sendToUser(reviewerId, envelope, subject);
        }
    }

    @ApplicationModuleListener
    void onUserNotificationCreated(UserNotificationCreatedEvent event) {
        safe("notification.created", event.notificationId(), () -> {
            var note = userNotificationLookupService.findById(event.notificationId()).orElse(null);
            if (note == null) {
                log.debug("notification.created: notification {} not found, skipping push",
                        event.notificationId());
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("notification_id", note.id().toString());
            data.put("event_type", note.eventType().name());
            if (note.queryRequestId() != null) {
                data.put("query_id", note.queryRequestId().toString());
            } else {
                data.putNull("query_id");
            }
            data.put("created_at", note.createdAt().toString());
            sendTo(event.userId(), "notification.created", data);
        });
    }

    /**
     * A bulk decision ({@code DefaultReviewService.bulkDecide}) decides each row with no
     * transaction of its own, so its decisions are published without one.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReviewDecisionMade(ReviewDecisionMadeEvent event) {
        safe("review.decision_made", event.queryRequestId(), () -> {
            var reviewerEmail = userQueryService.findById(event.reviewerId())
                    .map(UserView::email)
                    .orElse(null);
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            data.put("decision", event.decision().name());
            // Everyone who may hold the query in a review queue — every reviewer the plan names at
            // any stage (#1312) and the delegates covering them (#1366) — plus every open detail
            // page watching it gets this bare refetch trigger. Being named by a plan does not imply
            // the right to read the query, so who decided and the comment go to the submitter only.
            var trigger = serialize("review.decision_made", data.deepCopy());
            if (reviewerEmail != null) {
                data.put("reviewer", reviewerEmail);
            } else {
                data.putNull("reviewer");
            }
            if (event.comment() != null) {
                data.put("comment", event.comment());
            } else {
                data.putNull("comment");
            }
            var subject = NetworkZoneSubject.query(event.queryRequestId());
            // Submitter first: a failing audience lookup below must not cost them their push.
            sendTo(event.submitterId(), "review.decision_made", data, subject);
            Set<UUID> pushed = new HashSet<>(queryRequestLookupService.findById(event.queryRequestId())
                    .map(this::queueAudience)
                    .orElseGet(Set::of));
            pushed.forEach(userId -> sessionRegistry.sendToUser(userId, trigger, subject));
            pushed.add(event.submitterId());
            sendToWatchers(event.queryRequestId(), trigger, pushed);
        });
    }

    @ApplicationModuleListener
    void onAccessRequestSubmitted(AccessRequestSubmittedEvent event) {
        safe("access_request.created", event.accessRequestId(), () -> {
            var recipients = accessRequestLookupService
                    .findReviewerRecipients(event.accessRequestId());
            if (recipients.isEmpty()) {
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("access_request_id", event.accessRequestId().toString());
            data.put("requester_id", event.requesterId().toString());
            var envelope = serialize("access_request.created", data);
            var subject = NetworkZoneSubject.accessRequest(event.accessRequestId());
            for (var reviewerId : recipients) {
                sessionRegistry.sendToUser(reviewerId, envelope, subject);
            }
        });
    }

    @ApplicationModuleListener
    void onQueryCommentChanged(QueryCommentChangedEvent event) {
        safe("collab.comment", event.queryRequestId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("query_id", event.queryRequestId().toString());
            data.put("comment_id", event.commentId().toString());
            data.put("change_type", event.changeType().name());
            data.put("actor_id", event.actorId().toString());
            var envelope = serialize("collab.comment", data);
            var subject = NetworkZoneSubject.query(event.queryRequestId());
            for (var userId : event.recipientIds()) {
                sessionRegistry.sendToUser(userId, envelope, subject);
            }
        });
    }

    @ApplicationModuleListener
    void onAccessRequestStatusChanged(AccessRequestStatusChangedEvent event) {
        safe("access_request.status_changed", event.accessRequestId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("access_request_id", event.accessRequestId().toString());
            data.put("old_status", event.oldStatus().name());
            data.put("new_status", event.newStatus().name());
            sendTo(event.requesterId(), "access_request.status_changed", data,
                    NetworkZoneSubject.accessRequest(event.accessRequestId()));
        });
    }

    /**
     * Not an {@code @ApplicationModuleListener}: the detection pass publishes
     * {@link AnomalyDetectedEvent} with no transaction, where an after-commit listener never runs
     * — {@code fallbackExecution} runs the handler anyway, still off the detection thread.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAnomalyDetected(AnomalyDetectedEvent event) {
        safe("anomaly.detected", event.anomalyId(), () -> {
            ObjectNode data = objectMapper.createObjectNode();
            data.put("anomaly_id", event.anomalyId().toString());
            data.put("user_id", event.userId().toString());
            data.put("datasource_id", event.datasourceId().toString());
            data.put("feature", event.feature());
            data.put("score", event.score());
            var envelope = serialize("anomaly.detected", data);
            // Fan out to org admins (triage) and the subject user (their own badge).
            Set<UUID> recipients = new LinkedHashSet<>();
            userQueryService.findByOrganizationAndRole(event.organizationId(), UserRoleType.ADMIN)
                    .stream()
                    .filter(UserView::active)
                    .forEach(u -> recipients.add(u.id()));
            recipients.add(event.userId());
            for (var userId : recipients) {
                sessionRegistry.sendToUser(userId, envelope);
            }
        });
    }

    @ApplicationModuleListener
    void onAttestationCampaignOpened(AttestationCampaignOpenedEvent event) {
        safe("attestation.campaign_opened", event.campaignId(), () -> {
            var summary = attestationCampaignLookupService.findSummary(event.campaignId())
                    .orElse(null);
            if (summary == null) {
                return;
            }
            var recipients = attestationCampaignLookupService
                    .findRecipientUserIds(event.campaignId());
            if (recipients.isEmpty()) {
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("campaign_id", summary.id().toString());
            data.put("name", summary.name());
            data.put("due_at", summary.dueAt() != null ? summary.dueAt().toString() : null);
            var envelope = serialize("attestation.campaign_opened", data);
            for (var userId : recipients) {
                sessionRegistry.sendToUser(userId, envelope);
            }
        });
    }

    private void sendTo(UUID userId, String eventName, ObjectNode data) {
        var envelope = serialize(eventName, data);
        sessionRegistry.sendToUser(userId, envelope);
    }

    private void sendTo(UUID userId, String eventName, ObjectNode data, NetworkZoneSubject subject) {
        sessionRegistry.sendToUser(userId, serialize(eventName, data), subject);
    }

    private String serialize(String eventName, ObjectNode data) {
        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("event", eventName);
        envelope.put("timestamp", Instant.now(clock).toString());
        envelope.set("data", data);
        return envelope.toString();
    }

    /**
     * Everyone who may hold the query in a review queue: the reviewers the plan names at any stage
     * and the active delegates covering them on this datasource. Never the submitter.
     */
    private Set<UUID> queueAudience(QueryRequestSnapshot snapshot) {
        if (isPlanless(snapshot)) {
            // No delegates: a delegation never lends the override a plan-less request needs.
            return planlessDeciders(snapshot);
        }
        var audience = planReviewers(snapshot, false);
        audience.addAll(reviewDelegationLookupService.findActiveDelegateIds(
                snapshot.organizationId(), Set.copyOf(audience), DelegationScopeKind.DATASOURCE,
                snapshot.datasourceId()));
        audience.remove(snapshot.submittedByUserId());
        return audience;
    }

    /**
     * Pushes to the sessions watching the query, skipping users already reached by id, users who
     * are no longer active, and sessions whose network zone does not reach the query.
     */
    private void sendToWatchers(UUID queryId, String payload, Set<UUID> alreadyPushed) {
        Map<UUID, Boolean> active = new HashMap<>();
        var subject = NetworkZoneSubject.query(queryId);
        for (var watcher : queryWatchRegistry.watchers(queryId)) {
            if (alreadyPushed.contains(watcher.userId())) {
                continue;
            }
            // The watch was admitted once, at watch time; a user deactivated since then must not
            // keep receiving triggers for as long as their socket stays open.
            if (active.computeIfAbsent(watcher.userId(), id -> userQueryService.findById(id)
                    .map(UserView::active).orElse(false))) {
                sessionRegistry.sendToSession(watcher.userId(), watcher.session(), payload, subject);
            }
        }
    }

    /**
     * Active, non-submitter users the plan names — at its lowest stage only, or at every one. A
     * datasource with no review plan falls back to the users who can decide it (#1517).
     */
    private Set<UUID> planReviewers(QueryRequestSnapshot snapshot, boolean lowestStageOnly) {
        if (isPlanless(snapshot)) {
            return planlessDeciders(snapshot);
        }
        var approvers = planApprovers(snapshot);
        if (!lowestStageOnly) {
            return reviewersOf(snapshot, approvers);
        }
        var lowestStage = approvers.stream().mapToInt(ApproverRule::stage).min().orElse(0);
        return reviewersOf(snapshot,
                approvers.stream().filter(rule -> rule.stage() == lowestStage).toList());
    }

    /**
     * Active users the plan names at the stage that follows {@code completedStage}, minus the
     * submitter and the human a service account submitted for — neither may ever decide.
     */
    private Set<UUID> nextStageReviewers(QueryRequestSnapshot snapshot, int completedStage) {
        var approvers = planApprovers(snapshot);
        var nextStage = approvers.stream()
                .mapToInt(ApproverRule::stage)
                .filter(stage -> stage > completedStage)
                .min();
        if (nextStage.isEmpty()) {
            return Set.of();
        }
        var reviewers = reviewersOf(snapshot,
                approvers.stream().filter(rule -> rule.stage() == nextStage.getAsInt()).toList());
        if (snapshot.onBehalfOfUserId() != null) {
            reviewers.remove(snapshot.onBehalfOfUserId());
        }
        return reviewers;
    }

    private boolean isPlanless(QueryRequestSnapshot snapshot) {
        return reviewPlanLookupService.findForDatasource(snapshot.datasourceId()).isEmpty();
    }

    /**
     * Who can decide a request on a datasource with no review plan: active holders of both
     * {@code QUERY_REVIEW} and {@code REVIEW_OVERRIDE}, never a submitter identity (#1517).
     */
    private Set<UUID> planlessDeciders(QueryRequestSnapshot snapshot) {
        var reviewers = Set.copyOf(rolePermissionHolderLookupService.findUserIdsWithPermission(
                snapshot.organizationId(), Permission.QUERY_REVIEW));
        var candidates = rolePermissionHolderLookupService.findUserIdsWithPermission(
                        snapshot.organizationId(), Permission.REVIEW_OVERRIDE).stream()
                .filter(reviewers::contains)
                .filter(id -> !id.equals(snapshot.submittedByUserId()))
                .filter(id -> !id.equals(snapshot.onBehalfOfUserId()))
                .toList();
        Set<UUID> deciders = new LinkedHashSet<>();
        if (!candidates.isEmpty()) {
            userQueryService.findByIds(candidates).stream()
                    .filter(UserView::active)
                    .forEach(user -> deciders.add(user.id()));
        }
        return deciders;
    }

    private List<ApproverRule> planApprovers(QueryRequestSnapshot snapshot) {
        var plan = reviewPlanLookupService.findForDatasource(snapshot.datasourceId()).orElse(null);
        return plan == null || plan.approvers() == null ? List.of() : plan.approvers();
    }

    private Set<UUID> reviewersOf(QueryRequestSnapshot snapshot, List<ApproverRule> rules) {
        Set<UUID> reviewers = new LinkedHashSet<>();
        for (ApproverRule rule : rules) {
            if (rule.userId() != null) {
                userQueryService.findById(rule.userId())
                        .filter(UserView::active)
                        .filter(u -> !u.id().equals(snapshot.submittedByUserId()))
                        .ifPresent(u -> reviewers.add(u.id()));
            } else if (rule.role() != null) {
                userQueryService
                        .findByOrganizationAndRoleName(snapshot.organizationId(), rule.role())
                        .stream()
                        .filter(UserView::active)
                        .filter(u -> !u.id().equals(snapshot.submittedByUserId()))
                        .forEach(u -> reviewers.add(u.id()));
            }
        }
        return reviewers;
    }

    private String lookupDatasourceName(QueryRequestSnapshot snapshot) {
        try {
            var view = datasourceAdminService.getForAdmin(snapshot.datasourceId(),
                    snapshot.organizationId());
            return view != null ? view.name() : null;
        } catch (RuntimeException ex) {
            log.debug("Datasource name lookup failed for {}: {}", snapshot.datasourceId(),
                    ex.getMessage());
            return null;
        }
    }

    private void safe(String eventName, UUID subjectId, Runnable body) {
        try {
            body.run();
        } catch (RuntimeException ex) {
            log.error("Realtime dispatch for {} on subject {} failed", eventName, subjectId, ex);
        }
    }
}
