package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.access.events.GrantStaleEvent;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyLookupService;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyView;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotificationLookupService;
import com.bablsoft.accessflow.apigov.api.ApiRequestNotificationLookupService;
import com.bablsoft.accessflow.apigov.api.ApiRequestNotificationView;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignLookupService;
import com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent;
import com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.ReviewStages;
import com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent;
import com.bablsoft.accessflow.deploygov.api.DeploymentNotificationLookupService;
import com.bablsoft.accessflow.deploygov.api.DeploymentNotificationView;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.schemachange.api.SchemaChangeNotificationLookupService;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionNotificationView;
import com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Builds a {@link NotificationContext} from a query request id by composing the public-facing
 * facades exposed by the {@code core} module. Never reaches into {@code core/internal}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class NotificationContextBuilder {

    private final QueryRequestLookupService queryRequestLookupService;
    private final QueryRequestStateService queryRequestStateService;
    private final ReviewPlanLookupService reviewPlanLookupService;
    private final AiAnalysisLookupService aiAnalysisLookupService;
    private final DatasourceAdminService datasourceAdminService;
    private final UserQueryService userQueryService;
    private final LocalizationConfigService localizationConfigService;
    private final BehaviorAnomalyLookupService behaviorAnomalyLookupService;
    private final AttestationCampaignLookupService attestationCampaignLookupService;
    private final ApiRequestNotificationLookupService apiRequestNotificationLookupService;
    private final ApiConnectorNotificationLookupService apiConnectorNotificationLookupService;
    private final DeploymentNotificationLookupService deploymentNotificationLookupService;
    private final SchemaChangeNotificationLookupService schemaChangeNotificationLookupService;
    private final RolePermissionHolderLookupService rolePermissionHolderLookupService;
    private final NotificationsProperties properties;
    private final DatasourceLookupService datasourceLookupService;

    List<UUID> lookupPlanChannelIds(UUID datasourceId) {
        return reviewPlanLookupService.findForDatasource(datasourceId)
                .map(ReviewPlanSnapshot::notifyChannelIds)
                .orElse(List.of());
    }

    Optional<NotificationContext> build(NotificationEventType eventType, UUID queryRequestId,
                                        UUID reviewerUserId, String reviewerComment,
                                        Integer approvalTimeoutHours) {
        return buildQueryBacked(eventType, queryRequestId, reviewerUserId, reviewerComment,
                approvalTimeoutHours, null, null, null, null);
    }

    /**
     * Builds the context for a completed review stage (#1365), addressed to the approvers of the
     * stage that follows {@code completedStage}. Empty when the request has left
     * {@code PENDING_REVIEW} by the time this runs — delivery is asynchronous, and a rejection that
     * landed in between means nobody is being waited on any more.
     */
    Optional<NotificationContext> buildStageAdvanced(UUID queryRequestId, int completedStage) {
        return buildQueryBacked(NotificationEventType.REVIEW_STAGE_ADVANCED, queryRequestId, null,
                null, null, null, null, null, completedStage);
    }

    /**
     * Builds the context for a completed recurring occurrence (#627): the query-backed shape plus
     * the execution outcome the renderers need ("N rows in M ms", success vs failure). The single
     * recipient is the submitter (resolved by {@code resolveRecipients}).
     */
    Optional<NotificationContext> buildQueryExecuted(UUID queryRequestId,
                                                     com.bablsoft.accessflow.core.api.QueryStatus
                                                             executionStatus,
                                                     Long rowsAffected, Long durationMs) {
        return buildQueryBacked(NotificationEventType.QUERY_EXECUTED, queryRequestId, null, null,
                null, executionStatus, rowsAffected, durationMs, null);
    }

    private Optional<NotificationContext> buildQueryBacked(
            NotificationEventType eventType, UUID queryRequestId, UUID reviewerUserId,
            String reviewerComment, Integer approvalTimeoutHours,
            com.bablsoft.accessflow.core.api.QueryStatus executionStatus, Long rowsAffected,
            Long durationMs, Integer completedStage) {
        var snapshot = queryRequestLookupService.findById(queryRequestId).orElse(null);
        if (snapshot == null) {
            return Optional.empty();
        }
        if (eventType == NotificationEventType.REVIEW_STAGE_ADVANCED
                && snapshot.status() != QueryStatus.PENDING_REVIEW) {
            return Optional.empty();
        }
        var datasource = datasourceAdminService.getForAdmin(
                snapshot.datasourceId(), snapshot.organizationId());
        var submitter = userQueryService.findById(snapshot.submittedByUserId()).orElse(null);
        var reviewer = reviewerUserId != null
                ? userQueryService.findById(reviewerUserId).orElse(null)
                : null;
        var ai = aiAnalysisLookupService.findByQueryRequestId(queryRequestId).orElse(null);
        var plan = reviewPlanLookupService.findForDatasource(snapshot.datasourceId()).orElse(null);
        var recipients = resolveRecipients(eventType, snapshot, plan, submitter, completedStage);
        var locale = localizationConfigService.getOrDefault(snapshot.organizationId())
                .defaultLanguage();
        return Optional.of(new NotificationContext(
                eventType,
                snapshot.organizationId(),
                snapshot.id(),
                snapshot.queryType(),
                snapshot.sqlText(),
                truncate(snapshot.sqlText(), 200),
                truncate(snapshot.sqlText(), 300),
                ai != null ? ai.riskLevel() : null,
                ai != null ? ai.riskScore() : null,
                ai != null ? ai.summary() : null,
                snapshot.datasourceId(),
                datasource != null ? datasource.name() : null,
                snapshot.submittedByUserId(),
                submitter != null ? submitter.email() : null,
                submitter != null ? submitter.displayName() : null,
                null,
                reviewer != null ? reviewer.id() : null,
                reviewer != null ? reviewer.displayName() : null,
                reviewerComment,
                buildReviewUrl(snapshot.id()),
                recipients,
                Instant.now(),
                locale,
                approvalTimeoutHours,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                executionStatus, rowsAffected, durationMs));
    }

    private List<RecipientView> resolveRecipients(NotificationEventType eventType,
                                                  QueryRequestSnapshot snapshot,
                                                  ReviewPlanSnapshot plan,
                                                  UserView submitter,
                                                  Integer completedStage) {
        return switch (eventType) {
            // QUERY_ESCALATED targets the same reviewer set as QUERY_SUBMITTED — a routing policy
            // raised the approval bar, but the people who must act are still the plan's reviewers.
            // A datasource with no review plan has no approver rules; only REVIEW_OVERRIDE holders
            // can decide its requests (#1517), so they are the ones told.
            case QUERY_SUBMITTED, QUERY_ESCALATED -> plan == null
                    ? reviewOverrideHolders(snapshot)
                    : reviewersForLowestStage(plan, snapshot);
            // QUERY_EXECUTED (#627): a recurring occurrence completed — the submitter gets the
            // results, mirroring the approved/rejected recipient shape.
            case QUERY_APPROVED, QUERY_REJECTED, QUERY_EXECUTED -> submitter != null
                    ? List.of(toRecipient(submitter))
                    : List.of();
            case REVIEW_TIMEOUT -> reviewTimeoutRecipients(snapshot, submitter);
            // #622: an idle request escalates to the plan's reviewers PLUS every org admin — the
            // point of escalating is that the original reviewers have not acted, so telling only
            // them again would be a nudge, not an escalation.
            case REVIEW_ESCALATED -> escalationRecipients(plan, snapshot);
            // A nudge reminds exactly the people currently on the hook — the stage the request is
            // blocked on, not the plan's first stage — and deliberately does not copy admins. A
            // submitter can also nudge a request with no plan (#1455), which waits on the
            // REVIEW_OVERRIDE holders QUERY_SUBMITTED told.
            case REVIEW_NUDGE -> plan == null
                    ? reviewOverrideHolders(snapshot)
                    : reviewersForCurrentStage(plan, snapshot);
            // #1365: a stage just completed — the stage above it is now the one being waited on.
            case REVIEW_STAGE_ADVANCED -> reviewersForNextStage(plan, snapshot, completedStage);
            // AI_HIGH_RISK and BREAK_GLASS_EXECUTED both fan out to every active org admin (AF-385).
            case AI_HIGH_RISK, BREAK_GLASS_EXECUTED -> userQueryService
                    .findByOrganizationAndRole(snapshot.organizationId(), UserRoleType.ADMIN)
                    .stream()
                    .filter(UserView::active)
                    .map(NotificationContextBuilder::toRecipient)
                    .toList();
            case TEST -> submitter != null ? List.of(toRecipient(submitter)) : List.of();
            // Access (JIT) events are not query-backed; they are handled by AccessNotificationListener.
            // Anomaly events are built via buildAnomaly(...); weekly digests via buildWeeklyDigest(...).
            // Access (JIT), anomaly, digest, attestation, and API-request events are not query-backed
            // and are built/dispatched by their own listeners (AF-500: ApiNotificationListener).
            // Sensitive-export events are built via buildSensitiveResultExported(...).
            case ACCESS_REQUEST_SUBMITTED, ACCESS_REQUEST_APPROVED, ACCESS_REQUEST_REJECTED,
                 ACCESS_GRANT_EXPIRED, ACCESS_GRANT_REVOKED, ANOMALY_DETECTED, GRANT_STALE,
                 SENSITIVE_RESULT_EXPORTED, WEEKLY_DIGEST, ATTESTATION_CAMPAIGN_OPENED,
                 API_REQUEST_SUBMITTED, API_REQUEST_APPROVED, API_REQUEST_EXECUTED,
                 API_REQUEST_FAILED, API_CONNECTOR_OAUTH2_TOKEN_FAILED,
                 API_CONNECTOR_DRIFT, API_CONNECTOR_UNHEALTHY, API_CONNECTOR_BUDGET_EXCEEDED,
                 API_CONNECTOR_SECRET_STALE,
                 ERASURE_APPROVED,
                 DEPLOYMENT_SUBMITTED, DEPLOYMENT_APPROVED, DEPLOYMENT_REJECTED,
                 DEPLOYMENT_OUTCOME_FAILED, DEPLOYMENT_BREAK_GLASS_EXECUTED,
                 DEPLOYMENT_VERIFICATION_FAILED,
                 SCHEMA_CHANGE_PROMOTION_SUBMITTED, SCHEMA_CHANGE_PROMOTION_APPLIED,
                 SCHEMA_CHANGE_PROMOTION_FAILED, SCHEMA_DRIFT_DETECTED,
                 DATA_BUDGET_THRESHOLD_REACHED, DATA_BUDGET_EXHAUSTED -> List.of();
        };
    }

    /**
     * Builds the context for an approved data-erasure request (AF-499). Not query-backed: every
     * query field is null; the single recipient is the submitter so they learn their request was
     * approved, and the datasource is the one the request was filed on. Returns empty when the
     * submitter is unknown/inactive.
     *
     * <p>The name comes from {@code findRef}, which answers an id it cannot find with empty: the
     * notice then goes out unnamed, with nothing to catch. {@code findRef} checks no organization;
     * the id is the request's own datasource, which the lifecycle module checked when the request
     * was submitted.
     */
    Optional<NotificationContext> buildLifecycleErasure(ErasureRequestApprovedEvent event) {
        var submitter = userQueryService.findById(event.requestedBy())
                .filter(UserView::active)
                .orElse(null);
        if (submitter == null) {
            return Optional.empty();
        }
        var organizationId = event.organizationId();
        var datasourceName = datasourceLookupService.findRef(event.datasourceId())
                .map(DatasourceRef::name)
                .orElse(null);
        var locale = localizationConfigService.getOrDefault(organizationId).defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.ERASURE_APPROVED,
                organizationId,
                null, null, null, null, null, null, null, null,
                event.datasourceId(),
                datasourceName,
                null, null, null, null, null, null, null, null,
                List.of(toRecipient(submitter)),
                Instant.now(),
                locale,
                null));
    }

    /**
     * Builds the context for a behavioural anomaly (UBA, AF-383). Not query-backed: every
     * query/access field is null and the anomaly fields carry the signal. Recipients are the
     * organization's active ADMINs (mirroring {@code AI_HIGH_RISK}).
     */
    Optional<NotificationContext> buildAnomaly(UUID anomalyId, UUID organizationId) {
        var view = behaviorAnomalyLookupService.findById(organizationId, anomalyId).orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var recipients = userQueryService
                .findByOrganizationAndRole(organizationId, UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
        var locale = localizationConfigService.getOrDefault(organizationId).defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.ANOMALY_DETECTED,
                organizationId,
                null, null, null, null, null, null, null,
                view.aiSummary(),
                view.datasourceId(),
                view.datasourceName(),
                view.userId(),
                view.userEmail(),
                view.userDisplayName(),
                null, null, null, null,
                buildAnomalyUrl(),
                recipients,
                Instant.now(),
                locale,
                null,
                anomalyId,
                view.feature(),
                view.score(),
                view.observedValue(),
                view.baselineMean(),
                anomalyUserLabel(view),
                null,
                null, null, null,
                null));
    }

    /**
     * Builds the context for an unused-grant staleness nudge (#625). Not query-backed: the granted
     * resource rides in the {@code datasource*} fields (it may be an API connector — the
     * {@code grantResourceKind} says which) and the grant holder in the {@code submitter*} fields.
     * Recipients are the organization's active ADMINs, mirroring {@code ANOMALY_DETECTED}: they are
     * the party who can act on it, and telling one user about another's inactivity would leak
     * activity data across the tenant.
     *
     * <p>Returns empty when the organization has no active admin — with no one to nudge, there is
     * nothing to send.
     */
    Optional<NotificationContext> buildGrantStale(GrantStaleEvent event) {
        var recipients = userQueryService
                .findByOrganizationAndRole(event.organizationId(), UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
        if (recipients.isEmpty()) {
            return Optional.empty();
        }
        var locale = localizationConfigService.getOrDefault(event.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.GRANT_STALE,
                event.organizationId(),
                null, null, null, null, null, null, null, null,
                event.resourceId(),
                event.resourceName(),
                event.userId(),
                event.userEmail(),
                null,
                null, null, null, null,
                buildOverProvisionedAccessUrl(),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null, null,
                null, null, null, null,
                null, null, null,
                event.resourceKind(),
                event.daysSinceLastUse(),
                event.recommendation()));
    }

    /**
     * Builds the context for a sensitive result export (#626): a query result containing
     * classified columns left AccessFlow. The exporter (who may not be the query's submitter)
     * rides in the {@code submitter*} fields, the exported row count in
     * {@code executionRowsAffected}, and the preformatted classification list / format / trigger
     * in the {@code export*} fields. Recipients are the organization's active ADMINs, mirroring
     * {@code GRANT_STALE}: the export was already permitted by policy, so this is oversight, not
     * an approval loop. Returns empty when the organization has no active admin.
     */
    Optional<NotificationContext> buildSensitiveResultExported(SensitiveResultExportedEvent event) {
        var recipients = userQueryService
                .findByOrganizationAndRole(event.organizationId(), UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
        if (recipients.isEmpty()) {
            return Optional.empty();
        }
        String datasourceName = null;
        if (event.datasourceId() != null) {
            try {
                datasourceName = datasourceAdminService
                        .getForAdmin(event.datasourceId(), event.organizationId()).name();
            } catch (RuntimeException ex) {
                // The datasource may have been deleted since execution; the id still renders.
                log.debug("Datasource {} not resolvable for sensitive-export notification",
                        event.datasourceId(), ex);
            }
        }
        var classifications = event.classifications().stream()
                .map(Enum::name)
                .collect(Collectors.joining(", "));
        var locale = localizationConfigService.getOrDefault(event.organizationId())
                .defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.SENSITIVE_RESULT_EXPORTED,
                event.organizationId(),
                event.queryRequestId(),
                null, null, null, null, null, null, null,
                event.datasourceId(),
                datasourceName,
                event.exporterUserId(),
                event.exporterEmail(),
                null,
                null, null, null, null,
                buildReviewUrl(event.queryRequestId()),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null, null,
                null, null, null, null,
                null, event.rowCount(), null,
                null, null, null,
                event.format(),
                classifications,
                event.trigger()));
    }

    /**
     * Builds the context for the opt-in weekly dashboard digest (AF-498). Not query-backed: the single
     * recipient is the digest owner, and the digest counts ride on {@link WeeklyDigestData}. Returns
     * empty when the user no longer exists.
     */
    Optional<NotificationContext> buildWeeklyDigest(WeeklyDigestReadyEvent event) {
        var user = userQueryService.findById(event.userId()).orElse(null);
        if (user == null || !user.active()) {
            return Optional.empty();
        }
        var locale = localizationConfigService.getOrDefault(event.organizationId()).defaultLanguage();
        var digest = new WeeklyDigestData(event.weekStart(), event.weekEnd(), event.totalQueries(),
                event.pendingApprovals(), event.openAnomalies(), event.openSuggestions());
        return Optional.of(new NotificationContext(
                NotificationEventType.WEEKLY_DIGEST,
                event.organizationId(),
                null, null, null, null, null, null, null, null, null, null,
                user.id(),
                user.email(),
                user.displayName(),
                null, null, null, null,
                buildDashboardUrl(),
                List.of(toRecipient(user)),
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                digest,
                null, null, null,
                null));
    }

    /**
     * Builds the context for a freshly-opened attestation campaign (AF-384). Not query-backed: the
     * campaign fields carry the signal, recipients are the eligible reviewers plus active org admins
     * resolved by the attestation module. Returns empty when the campaign no longer exists.
     */
    Optional<NotificationContext> buildAttestationCampaign(UUID campaignId, UUID organizationId) {
        var summary = attestationCampaignLookupService.findSummary(campaignId).orElse(null);
        if (summary == null) {
            return Optional.empty();
        }
        var recipientIds = attestationCampaignLookupService.findRecipientUserIds(campaignId);
        var recipients = recipientIds.stream()
                .map(userQueryService::findById)
                .flatMap(Optional::stream)
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
        var locale = localizationConfigService.getOrDefault(organizationId).defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.ATTESTATION_CAMPAIGN_OPENED,
                organizationId,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                buildAttestationUrl(),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                summary.id(), summary.name(), summary.dueAt(),
                null));
    }

    /**
     * Builds the context for an API-request notification (AF-500). Not query-backed: the connector
     * name rides in {@code datasourceName} and the call summary in {@code justification}. SUBMITTED
     * fans out to active reviewers + admins (excluding the submitter); APPROVED/EXECUTED/FAILED go to
     * the submitter, except a break-glass EXECUTED which fans out to org admins.
     */
    Optional<NotificationContext> buildApiRequest(NotificationEventType eventType, UUID apiRequestId) {
        var view = apiRequestNotificationLookupService.find(apiRequestId).orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var submitter = userQueryService.findById(view.submittedByUserId()).orElse(null);
        var recipients = apiRecipients(eventType, view);
        var locale = localizationConfigService.getOrDefault(view.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                eventType,
                view.organizationId(),
                null,
                null, null, null, null,
                view.aiRiskLevel(),
                view.aiRiskScore(),
                view.aiSummary(),
                view.connectorId(),
                view.connectorName(),
                view.submittedByUserId(),
                submitter != null ? submitter.email() : null,
                submitter != null ? submitter.displayName() : null,
                view.verb() + " " + view.requestPath(),
                null, null, null,
                buildApiRequestUrl(apiRequestId),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                apiRequestId,
                null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null,
                null,
                isApiBreakGlass(eventType, view)));
    }

    /** The one API event that alerts the admins instead of telling the submitter. */
    private static boolean isApiBreakGlass(NotificationEventType eventType, ApiRequestNotificationView view) {
        return eventType == NotificationEventType.API_REQUEST_EXECUTED
                && view.submissionReason() == com.bablsoft.accessflow.core.api.SubmissionReason.EMERGENCY_ACCESS;
    }

    private List<RecipientView> apiRecipients(NotificationEventType eventType, ApiRequestNotificationView view) {
        boolean breakGlassExecuted = isApiBreakGlass(eventType, view);
        // #622: a nudge reminds the same people API_REQUEST_SUBMITTED alerted; an escalation adds
        // admins, because the point is that those reviewers did not act.
        var escalation = eventType == NotificationEventType.REVIEW_ESCALATED;
        var nudge = eventType == NotificationEventType.REVIEW_NUDGE;
        if (eventType == NotificationEventType.API_REQUEST_SUBMITTED || breakGlassExecuted
                || escalation || nudge) {
            var roles = breakGlassExecuted
                    ? List.of(UserRoleType.ADMIN)
                    : List.of(UserRoleType.REVIEWER, UserRoleType.ADMIN);
            return roles.stream()
                    .flatMap(r -> userQueryService.findByOrganizationAndRole(view.organizationId(), r).stream())
                    .filter(UserView::active)
                    .filter(u -> !u.id().equals(view.submittedByUserId()))
                    // The human a service account submitted for may not decide either (#1455).
                    .filter(u -> !nudge || !u.id().equals(view.onBehalfOfUserId()))
                    .distinct()
                    .map(NotificationContextBuilder::toRecipient)
                    .toList();
        }
        var submitter = userQueryService.findById(view.submittedByUserId())
                .filter(UserView::active).orElse(null);
        return submitter != null ? List.of(toRecipient(submitter)) : List.of();
    }

    /**
     * Builds the context for a deployment notification (#695). Not query-backed: the pipeline rides
     * in {@code datasourceId}/{@code datasourceName}, the environment/version/outcome in the
     * {@code deployment*} fields, and the submission (or break-glass) justification in
     * {@code justification}, and the run provenance / change-ticket inputs in {@code deployment}
     * (#991). {@code reviewUrl} deep-links the deployment detail page.
     * SUBMITTED fans out to the eligible reviewers, OUTCOME_FAILED to the reviewers who approved,
     * BREAK_GLASS_EXECUTED to every active org admin, REVIEW_NUDGE to the eligible reviewers who
     * have not decided, REVIEW_ESCALATED to those plus every active org admin (#985, never the
     * submitter), and APPROVED/REJECTED to the submitter.
     */
    Optional<NotificationContext> buildDeployment(NotificationEventType eventType,
                                                  UUID deploymentRequestId,
                                                  DeploymentOutcome outcome,
                                                  String decisionReason) {
        var view = deploymentNotificationLookupService.find(deploymentRequestId).orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var submitter = userQueryService.findById(view.submittedByUserId()).orElse(null);
        var recipients = deploymentRecipients(eventType, view);
        var locale = localizationConfigService.getOrDefault(view.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                eventType,
                view.organizationId(),
                null,
                null, null, null, null,
                view.aiRiskLevel(),
                view.aiRiskScore(),
                view.aiSummary(),
                view.pipelineId(),
                view.pipelineName(),
                view.submittedByUserId(),
                submitter != null ? submitter.email() : null,
                submitter != null ? submitter.displayName() : null,
                view.justification(),
                null, null, null,
                buildDeploymentUrl(deploymentRequestId),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                deploymentRequestId,
                view.environmentName(),
                view.version(),
                outcome,
                decisionReason,
                null, null, null, null, null,
                null,
                new NotificationContext.DeploymentDetails(view.commitSha(), view.artifactRef(),
                        view.runUrl(), view.changeTicketRequired(), view.activeFreezeReason())));
    }

    private List<RecipientView> deploymentRecipients(NotificationEventType eventType,
                                                     DeploymentNotificationView view) {
        return switch (eventType) {
            case DEPLOYMENT_SUBMITTED -> toActiveRecipients(
                    deploymentNotificationLookupService.findEligibleReviewerUserIds(view.id()));
            // The reviewers who granted the deployment learn it failed or was rolled back.
            case DEPLOYMENT_OUTCOME_FAILED -> toActiveRecipients(
                    deploymentNotificationLookupService.findApproverUserIds(view.id()));
            // #1026: a breached verification also reaches the submitter, the person most able to
            // roll back. Auto-approved and break-glass requests have no approvers: submitter only.
            case DEPLOYMENT_VERIFICATION_FAILED -> {
                var ids = new LinkedHashSet<>(
                        deploymentNotificationLookupService.findApproverUserIds(view.id()));
                ids.add(view.submittedByUserId());
                yield toActiveRecipients(List.copyOf(ids));
            }
            // #985: a nudge reminds the eligible reviewers who have not decided yet; an escalation
            // adds every active org admin, because the point is that those reviewers did not act.
            // Notify-only — neither widens who may decide, and the submitter is never included.
            // The human a service account submitted for may not decide either (#1455).
            case REVIEW_NUDGE -> toActiveRecipients(undecidedDeploymentReviewers(view).stream()
                    .filter(id -> !id.equals(view.onBehalfOfUserId()))
                    .toList());
            case REVIEW_ESCALATED -> {
                var ids = new LinkedHashSet<>(undecidedDeploymentReviewers(view));
                userQueryService.findByOrganizationAndRole(view.organizationId(), UserRoleType.ADMIN)
                        .forEach(admin -> ids.add(admin.id()));
                ids.remove(view.submittedByUserId());
                yield toActiveRecipients(List.copyOf(ids));
            }
            case DEPLOYMENT_BREAK_GLASS_EXECUTED -> userQueryService
                    .findByOrganizationAndRole(view.organizationId(), UserRoleType.ADMIN)
                    .stream()
                    .filter(UserView::active)
                    .map(NotificationContextBuilder::toRecipient)
                    .toList();
            default -> userQueryService.findById(view.submittedByUserId())
                    .filter(UserView::active)
                    .map(u -> List.of(toRecipient(u)))
                    .orElse(List.of());
        };
    }

    private List<UUID> undecidedDeploymentReviewers(DeploymentNotificationView view) {
        var decided = Set.copyOf(
                deploymentNotificationLookupService.findDecidedReviewerUserIds(view.id()));
        return deploymentNotificationLookupService.findEligibleReviewerUserIds(view.id()).stream()
                .filter(id -> !decided.contains(id))
                .filter(id -> !id.equals(view.submittedByUserId()))
                .toList();
    }

    /**
     * Builds the context for a schema-change promotion notification (#882). Not query-backed: the
     * pipeline rides in {@code datasourceId}/{@code datasourceName}, the environment in
     * {@code environmentName} and the promoter in {@code submittedByUserId}. {@code reviewUrl}
     * points where the promotion is acted on — the request-group review queue for SUBMITTED, the
     * promoter's request groups otherwise — the same targets as the in-app bell.
     */
    Optional<NotificationContext> buildSchemaChangePromotion(NotificationEventType eventType,
                                                             UUID promotionId) {
        var view = schemaChangeNotificationLookupService.findPromotion(promotionId).orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var promoter = view.promotedBy() != null
                ? userQueryService.findById(view.promotedBy()).orElse(null) : null;
        var recipients = schemaChangeRecipients(eventType, view);
        var locale = localizationConfigService.getOrDefault(view.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                eventType,
                view.organizationId(),
                null,
                null, null, null, null,
                null, null, null,
                view.pipelineId(),
                view.pipelineName(),
                view.promotedBy(),
                promoter != null ? promoter.email() : null,
                promoter != null ? promoter.displayName() : null,
                null,
                null, null, null,
                buildAppUrl(eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED
                        ? "/request-groups/reviews" : "/request-groups"),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                null,
                view.environmentName(),
                null, null, null,
                view.id(),
                view.changeSetName(),
                view.status() != null ? view.status().name() : null,
                view.errorMessage(),
                null));
    }

    /**
     * Builds the context for {@code SCHEMA_DRIFT_DETECTED} (#882): the pipeline in
     * {@code datasourceId}/{@code datasourceName}, the environment in {@code environmentName}, and
     * the number of newly opened findings in {@code driftNewFindingCount}. Recipients are every
     * active {@code SCHEMA_CHANGE_MANAGE} holder; {@code reviewUrl} opens the drift page (#883).
     * Empty when the pipeline or environment is gone.
     */
    Optional<NotificationContext> buildSchemaDrift(SchemaDriftDetectedEvent event) {
        var view = schemaChangeNotificationLookupService
                .findDriftTarget(event.organizationId(), event.pipelineId(), event.environmentId())
                .orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var recipients = toActiveRecipients(rolePermissionHolderLookupService
                .findUserIdsWithPermission(view.organizationId(), Permission.SCHEMA_CHANGE_MANAGE));
        var locale = localizationConfigService.getOrDefault(view.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                NotificationEventType.SCHEMA_DRIFT_DETECTED,
                view.organizationId(),
                null,
                null, null, null, null,
                null, null, null,
                view.pipelineId(),
                view.pipelineName(),
                null, null, null,
                null,
                null, null, null,
                buildAppUrl("/schema-drift"),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                null,
                view.environmentName(),
                null, null, null,
                null, null, null, null,
                event.newFindingCount()));
    }

    /**
     * Builds the context for a data-budget crossing (#942): the datasource in
     * {@code datasourceId}/{@code datasourceName}, the budget's user in the {@code submitter*}
     * fields and the usage in {@code dataBudget}. A warning reaches that user only; exhaustion also
     * reaches every active {@code DATA_BUDGET_MANAGE} holder, deduplicated when the user is one.
     * {@code reviewUrl} opens the query editor. Empty when the user is gone or inactive and nobody
     * else is to be told.
     */
    Optional<NotificationContext> buildDataBudget(DataBudgetThresholdCrossedEvent event) {
        var eventType = event.exhausted()
                ? NotificationEventType.DATA_BUDGET_EXHAUSTED
                : NotificationEventType.DATA_BUDGET_THRESHOLD_REACHED;
        var ids = new LinkedHashSet<UUID>();
        ids.add(event.userId());
        if (event.exhausted()) {
            ids.addAll(rolePermissionHolderLookupService
                    .findUserIdsWithPermission(event.organizationId(), Permission.DATA_BUDGET_MANAGE));
        }
        var recipients = toActiveRecipients(List.copyOf(ids));
        if (recipients.isEmpty()) {
            return Optional.empty();
        }
        var user = userQueryService.findById(event.userId()).orElse(null);
        var locale = localizationConfigService.getOrDefault(event.organizationId()).defaultLanguage();
        var notice = new DataBudgetNotice(event.budgetId(), event.budgetName(), event.exhausted(),
                event.warnThresholdPercent(), event.usedPercent(), event.maxRows(), event.maxBytes(),
                event.usedRows(), event.usedBytes(), event.windowMinutes(), event.breachAction());
        return Optional.of(new NotificationContext(
                eventType,
                event.organizationId(),
                null,
                null, null, null, null,
                null, null, null,
                event.datasourceId(),
                datasourceName(event.datasourceId(), event.organizationId()),
                event.userId(),
                user != null ? user.email() : null,
                user != null ? user.displayName() : null,
                null,
                null, null, null,
                buildAppUrl("/editor"),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                null, null, null, null, null,
                null, null, null, null,
                null,
                notice));
    }

    private String datasourceName(UUID datasourceId, UUID organizationId) {
        if (datasourceId == null) {
            return null;
        }
        try {
            var datasource = datasourceAdminService.getForAdmin(datasourceId, organizationId);
            return datasource != null ? datasource.name() : null;
        } catch (DatasourceNotFoundException ex) {
            log.debug("Datasource {} vanished before its data-budget notification", datasourceId);
            return null;
        }
    }

    private List<RecipientView> schemaChangeRecipients(NotificationEventType eventType,
                                                       SchemaChangePromotionNotificationView view) {
        if (eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED) {
            return toActiveRecipients(
                    schemaChangeNotificationLookupService.findEligibleReviewerUserIds(view.id()));
        }
        // APPLIED / FAILED: the promoter learns how their promotion ended.
        return view.promotedBy() == null ? List.of() : userQueryService.findById(view.promotedBy())
                .filter(UserView::active)
                .map(u -> List.of(toRecipient(u)))
                .orElse(List.of());
    }

    private List<RecipientView> toActiveRecipients(List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return userQueryService.findByIds(userIds).stream()
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
    }

    private URI buildAppUrl(String path) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + path);
    }

    private URI buildApiRequestUrl(UUID apiRequestId) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/api-requests/" + apiRequestId);
    }

    /**
     * Builds the context for a connector-scoped alert — OAuth2 token failure (AF-500 / #506), schema
     * drift or an unhealthy connector (#895). Not query-backed: the connector name rides in
     * {@code datasourceName} and the connector id in {@code datasourceId}. {@code detail} (drift
     * finding count / last probe error, may be null) rides in {@code reviewerComment} — the only
     * free-text slot no connector event otherwise uses. Recipients are the organization's active
     * ADMINs. Drift links to the settings page's drift tab. Returns empty when the connector no
     * longer exists.
     */
    Optional<NotificationContext> buildApiConnector(NotificationEventType eventType, UUID connectorId,
                                                    String detail) {
        return buildApiConnector(eventType, connectorId, detail, null);
    }

    /** {@code autoAccepted} is set only for {@code API_CONNECTOR_DRIFT} (#1329); {@code null} otherwise. */
    Optional<NotificationContext> buildApiConnector(NotificationEventType eventType, UUID connectorId,
                                                    String detail, Boolean autoAccepted) {
        var view = apiConnectorNotificationLookupService.find(connectorId).orElse(null);
        if (view == null) {
            return Optional.empty();
        }
        var recipients = userQueryService
                .findByOrganizationAndRole(view.organizationId(), UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .map(NotificationContextBuilder::toRecipient)
                .toList();
        var locale = localizationConfigService.getOrDefault(view.organizationId()).defaultLanguage();
        return Optional.of(new NotificationContext(
                eventType,
                view.organizationId(),
                null, null, null, null, null, null, null, null,
                connectorId,
                view.name(),
                null, null, null, null, null, null,
                detail,
                buildApiConnectorUrl(connectorId, eventType),
                recipients,
                Instant.now(),
                locale,
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null,
                autoAccepted,
                false));
    }

    private URI buildApiConnectorUrl(UUID connectorId, NotificationEventType eventType) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        var tab = eventType == NotificationEventType.API_CONNECTOR_DRIFT ? "?tab=drift" : "";
        return URI.create(trimmed + "/api-connectors/" + connectorId + "/settings" + tab);
    }

    private URI buildAttestationUrl() {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/reviews/attestations");
    }

    private URI buildDashboardUrl() {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/dashboard");
    }

    private static String anomalyUserLabel(BehaviorAnomalyView view) {
        if (view.userDisplayName() != null && !view.userDisplayName().isBlank()) {
            return view.userDisplayName();
        }
        return view.userEmail() != null ? view.userEmail() : view.userId().toString();
    }

    private URI buildOverProvisionedAccessUrl() {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/admin/over-provisioned-access");
    }

    private URI buildAnomalyUrl() {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/admin/anomalies");
    }

    private List<RecipientView> reviewTimeoutRecipients(QueryRequestSnapshot snapshot,
                                                        UserView submitter) {
        var byUserId = new LinkedHashMap<UUID, RecipientView>();
        if (submitter != null) {
            byUserId.put(submitter.id(), toRecipient(submitter));
        }
        userQueryService
                .findByOrganizationAndRole(snapshot.organizationId(), UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .forEach(u -> byUserId.putIfAbsent(u.id(), toRecipient(u)));
        return List.copyOf(byUserId.values());
    }

    /**
     * Escalation recipients (#622): the plan's current reviewers, then every active org admin, in
     * that order and de-duplicated — an admin who is also a named reviewer appears once.
     */
    private List<RecipientView> escalationRecipients(ReviewPlanSnapshot plan,
                                                     QueryRequestSnapshot snapshot) {
        var byUserId = new LinkedHashMap<UUID, RecipientView>();
        reviewersForCurrentStage(plan, snapshot)
                .forEach(recipient -> byUserId.putIfAbsent(recipient.userId(), recipient));
        userQueryService
                .findByOrganizationAndRole(snapshot.organizationId(), UserRoleType.ADMIN)
                .stream()
                .filter(UserView::active)
                .forEach(user -> byUserId.putIfAbsent(user.id(), toRecipient(user)));
        return List.copyOf(byUserId.values());
    }

    /**
     * Active users who can decide a plan-less request — holders of both {@code QUERY_REVIEW} and
     * {@code REVIEW_OVERRIDE} — never a submitter identity of the request.
     */
    private List<RecipientView> reviewOverrideHolders(QueryRequestSnapshot snapshot) {
        var reviewers = Set.copyOf(rolePermissionHolderLookupService
                .findUserIdsWithPermission(snapshot.organizationId(), Permission.QUERY_REVIEW));
        return toActiveRecipients(rolePermissionHolderLookupService
                .findUserIdsWithPermission(snapshot.organizationId(), Permission.REVIEW_OVERRIDE)
                .stream()
                .filter(reviewers::contains)
                .toList())
                .stream()
                .filter(recipient -> !recipient.userId().equals(snapshot.submittedByUserId()))
                .filter(recipient -> !recipient.userId().equals(snapshot.onBehalfOfUserId()))
                .toList();
    }

    /**
     * Reviewers at the plan's lowest stage. Correct for events that fire at submission, when the
     * lowest stage is by definition the one being waited on.
     */
    private List<RecipientView> reviewersForLowestStage(ReviewPlanSnapshot plan,
                                                        QueryRequestSnapshot snapshot) {
        if (plan == null || plan.approvers() == null || plan.approvers().isEmpty()) {
            return List.of();
        }
        var lowestStage = plan.approvers().stream()
                .mapToInt(ApproverRule::stage)
                .min()
                .orElse(0);
        return reviewersAtStage(plan, snapshot, lowestStage);
    }

    /**
     * Reviewers at the stage the request is actually blocked on (#622). Escalations and nudges fire
     * hours or days after submission, by which time a multi-stage request may have moved on — so
     * unlike the submission-time events these must not assume the lowest stage. Getting this wrong
     * is not a near miss: it reminds the reviewers who already decided and leaves the ones who have
     * to act uninformed, which is the exact failure the feature exists to prevent. The human a
     * service account submitted for may not decide either, so they are left out like the submitter.
     */
    private List<RecipientView> reviewersForCurrentStage(ReviewPlanSnapshot plan,
                                                         QueryRequestSnapshot snapshot) {
        if (plan == null || plan.approvers() == null || plan.approvers().isEmpty()) {
            return List.of();
        }
        var decisions = queryRequestStateService.listDecisions(snapshot.id());
        return reviewersAtStage(plan, snapshot,
                ReviewStages.current(plan, decisions, plan.minApprovalsRequired())).stream()
                .filter(recipient -> !recipient.userId().equals(snapshot.onBehalfOfUserId()))
                .toList();
    }

    /**
     * Reviewers of the stage that follows {@code completedStage} (#1365). The stage comes from the
     * event rather than from {@link ReviewStages#current}: this class only knows the plan's own
     * minimum, and a routing policy that raised it would make the two disagree about which stage
     * is current. Leaves out the human a service account submitted for, and anyone who has
     * already decided at that next stage (delivery is asynchronous, so a fast approver may have).
     * A decision at an earlier stage excludes nobody: a reviewer named at two stages still owes
     * the later vote, and the request is waiting on them.
     */
    private List<RecipientView> reviewersForNextStage(ReviewPlanSnapshot plan,
                                                      QueryRequestSnapshot snapshot,
                                                      Integer completedStage) {
        if (completedStage == null || plan == null || plan.approvers() == null) {
            return List.of();
        }
        var nextStage = plan.approvers().stream()
                .mapToInt(ApproverRule::stage)
                .filter(stage -> stage > completedStage)
                .min();
        if (nextStage.isEmpty()) {
            return List.of();
        }
        var excluded = new LinkedHashSet<UUID>();
        if (snapshot.onBehalfOfUserId() != null) {
            excluded.add(snapshot.onBehalfOfUserId());
        }
        for (var decision : queryRequestStateService.listDecisions(snapshot.id())) {
            if (decision.stage() != nextStage.getAsInt()) {
                continue;
            }
            excluded.add(decision.reviewerId());
            if (decision.onBehalfOfUserId() != null) {
                excluded.add(decision.onBehalfOfUserId());
            }
        }
        return reviewersAtStage(plan, snapshot, nextStage.getAsInt()).stream()
                .filter(recipient -> !excluded.contains(recipient.userId()))
                .toList();
    }

    private List<RecipientView> reviewersAtStage(ReviewPlanSnapshot plan,
                                                 QueryRequestSnapshot snapshot, int stage) {
        var rules = plan.approvers().stream()
                .filter(r -> r.stage() == stage)
                .toList();
        var byUserId = new LinkedHashMap<UUID, RecipientView>();
        for (ApproverRule rule : rules) {
            if (rule.userId() != null) {
                userQueryService.findById(rule.userId())
                        .filter(UserView::active)
                        .filter(u -> !u.id().equals(snapshot.submittedByUserId()))
                        .ifPresent(u -> byUserId.putIfAbsent(u.id(), toRecipient(u)));
            } else if (rule.role() != null) {
                userQueryService.findByOrganizationAndRoleName(snapshot.organizationId(),
                                rule.role())
                        .stream()
                        .filter(UserView::active)
                        .filter(u -> !u.id().equals(snapshot.submittedByUserId()))
                        .forEach(u -> byUserId.putIfAbsent(u.id(), toRecipient(u)));
            }
        }
        return byUserId.values().stream()
                .sorted(Comparator.comparing(RecipientView::email,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
    }

    private URI buildReviewUrl(UUID queryRequestId) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/queries/" + queryRequestId);
    }

    private URI buildDeploymentUrl(UUID deploymentRequestId) {
        var base = properties.publicBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + "/deployments/" + deploymentRequestId);
    }

    private static RecipientView toRecipient(UserView user) {
        return new RecipientView(user.id(), user.email(), user.displayName());
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        var stripped = text.strip();
        if (stripped.length() <= max) {
            return stripped;
        }
        return stripped.substring(0, max) + "…";
    }
}
