package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.access.events.GrantStaleEvent;
import com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent;
import com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import com.bablsoft.accessflow.notifications.internal.strategy.NotificationChannelStrategy;
import com.bablsoft.accessflow.notifications.internal.strategy.SlackDirectMessageSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Orchestrator that routes a notification event to the active channels configured for the
 * triggering review plan (or organization, for {@link NotificationEventType#AI_HIGH_RISK}).
 *
 * <p>All per-channel exceptions are caught individually so a misconfigured channel cannot
 * affect any other delivery, and listeners can swallow the dispatcher's own exceptions to
 * keep the workflow state machine isolated from notification failures.
 *
 * <p>A recipient's own settings (#1484) take them off the inbox and the email, which address people.
 * Every other channel belongs to the organization and gets the context as it was built. An email that a
 * recipient wants later goes to the {@link NotificationDigestQueue} instead (#1485). A recipient can also
 * ask for a personal Slack message, which is sent in addition to all of these (#1486).
 *
 * <p>The recipients' inbox rows are written first and commit by themselves, in
 * {@link UserNotificationService#recordForUsers}'s own transaction, as long as the caller holds
 * none. {@link NotificationListener} says why no caller does.
 */
@Component
@Slf4j
class NotificationDispatcher {

    private final NotificationContextBuilder contextBuilder;
    private final NotificationChannelRepository channelRepository;
    private final UserNotificationService userNotificationService;
    private final ObjectMapper objectMapper;
    private final SystemEmailFallback systemEmailFallback;
    private final NotificationDeliveryPlanner deliveryPlanner;
    private final NotificationDigestQueue digestQueue;
    private final SlackDirectMessageSender slackDirectMessageSender;
    private final Clock clock;
    private final Map<NotificationChannelType, NotificationChannelStrategy> strategies;

    NotificationDispatcher(NotificationContextBuilder contextBuilder,
                           NotificationChannelRepository channelRepository,
                           UserNotificationService userNotificationService,
                           ObjectMapper objectMapper,
                           SystemEmailFallback systemEmailFallback,
                           NotificationDeliveryPlanner deliveryPlanner,
                           NotificationDigestQueue digestQueue,
                           SlackDirectMessageSender slackDirectMessageSender,
                           Clock clock,
                           List<NotificationChannelStrategy> strategyBeans) {
        this.contextBuilder = contextBuilder;
        this.channelRepository = channelRepository;
        this.userNotificationService = userNotificationService;
        this.objectMapper = objectMapper;
        this.systemEmailFallback = systemEmailFallback;
        this.deliveryPlanner = deliveryPlanner;
        this.digestQueue = digestQueue;
        this.slackDirectMessageSender = slackDirectMessageSender;
        this.clock = clock;
        var map = new EnumMap<NotificationChannelType, NotificationChannelStrategy>(
                NotificationChannelType.class);
        for (NotificationChannelStrategy strategy : strategyBeans) {
            map.put(strategy.supports(), strategy);
        }
        this.strategies = map;
    }

    void dispatch(NotificationEventType eventType, UUID queryRequestId,
                  UUID reviewerUserId, String reviewerComment,
                  Integer approvalTimeoutHours) {
        var contextOpt = contextBuilder.build(eventType, queryRequestId, reviewerUserId,
                reviewerComment, approvalTimeoutHours);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping {} for unknown query {}", eventType, queryRequestId);
            return;
        }
        deliver(eventType, contextOpt.get());
    }

    /** Dispatch a completed review stage (#1365) to the next stage's approvers, through the review
     *  plan's channels like the submission-time review request. */
    void dispatchStageAdvanced(UUID queryRequestId, int completedStage) {
        var contextOpt = contextBuilder.buildStageAdvanced(queryRequestId, completedStage);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping REVIEW_STAGE_ADVANCED for query {} (unknown or no longer pending)",
                    queryRequestId);
            return;
        }
        deliver(NotificationEventType.REVIEW_STAGE_ADVANCED, contextOpt.get());
    }

    /** Dispatch a completed recurring occurrence (#627) to the submitter, with the execution
     *  outcome riding on the context so the email strategy can attach the results CSV. Routed
     *  through the review plan's channels like every other submitter-targeted event. */
    void dispatchQueryExecuted(UUID queryRequestId,
                               com.bablsoft.accessflow.core.api.QueryStatus executionStatus,
                               Long rowsAffected, Long durationMs) {
        var contextOpt = contextBuilder.buildQueryExecuted(queryRequestId, executionStatus,
                rowsAffected, durationMs);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping QUERY_EXECUTED for unknown query {}", queryRequestId);
            return;
        }
        deliver(NotificationEventType.QUERY_EXECUTED, contextOpt.get());
    }

    /** Dispatch a behavioural anomaly (UBA, AF-383) — non-query-backed; fans out to all active
     *  org channels, mirroring {@code AI_HIGH_RISK}. */
    void dispatchAnomaly(UUID anomalyId, UUID organizationId) {
        var contextOpt = contextBuilder.buildAnomaly(anomalyId, organizationId);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping ANOMALY_DETECTED for unknown anomaly {}", anomalyId);
            return;
        }
        deliver(NotificationEventType.ANOMALY_DETECTED, contextOpt.get());
    }

    /** Dispatch the opt-in weekly digest (AF-498) — non-query-backed and personal: it reaches only
     *  its owner, by email and in-app, never a shared chat channel or webhook (#1519). */
    void dispatchWeeklyDigest(com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent event) {
        var contextOpt = contextBuilder.buildWeeklyDigest(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping WEEKLY_DIGEST for unknown/inactive user {}", event.userId());
            return;
        }
        deliver(NotificationEventType.WEEKLY_DIGEST, contextOpt.get());
    }

    /** Dispatch a freshly-opened attestation campaign (AF-384) — non-query-backed; fans out to all
     *  active org channels, mirroring {@code ANOMALY_DETECTED}. */
    void dispatchAttestationCampaignOpened(UUID campaignId, UUID organizationId) {
        var contextOpt = contextBuilder.buildAttestationCampaign(campaignId, organizationId);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping ATTESTATION_CAMPAIGN_OPENED for unknown campaign {}", campaignId);
            return;
        }
        deliver(NotificationEventType.ATTESTATION_CAMPAIGN_OPENED, contextOpt.get());
    }

    /** Dispatch a staleness nudge for an unused standing grant (#625) — non-query-backed; fans out
     *  to all active org channels, mirroring {@code ANOMALY_DETECTED}. Advisory only: it never pages
     *  (no PagerDutyTrigger maps to it) and never opens a ticket (no TicketingTrigger does). */
    void dispatchGrantStale(GrantStaleEvent event) {
        var contextOpt = contextBuilder.buildGrantStale(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping GRANT_STALE for grant summary {}", event.summaryId());
            return;
        }
        deliver(NotificationEventType.GRANT_STALE, contextOpt.get());
    }

    /** Dispatch a sensitive result export (#626) — a query result containing classified columns
     *  left AccessFlow. Fans out to all active org channels, mirroring {@code GRANT_STALE}.
     *  Advisory only: it never pages (no PagerDutyTrigger maps to it) and never opens a ticket
     *  (no TicketingTrigger does). */
    void dispatchSensitiveResultExported(SensitiveResultExportedEvent event) {
        var contextOpt = contextBuilder.buildSensitiveResultExported(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping SENSITIVE_RESULT_EXPORTED for query {}", event.queryRequestId());
            return;
        }
        deliver(NotificationEventType.SENSITIVE_RESULT_EXPORTED, contextOpt.get());
    }

    /** Dispatch an approved-erasure notification (AF-499) to its submitter. It reaches no channel —
     *  see {@code resolveChannels}. */
    void dispatchErasureApproved(ErasureRequestApprovedEvent event) {
        var contextOpt = contextBuilder.buildLifecycleErasure(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping ERASURE_APPROVED for unknown/inactive submitter {}",
                    event.requestedBy());
            return;
        }
        deliver(NotificationEventType.ERASURE_APPROVED, contextOpt.get());
    }

    /** Dispatch an API-request notification (AF-500) — non-query-backed; recipients resolved by the
     *  context builder (reviewers/admins for SUBMITTED, submitter for terminal events). */
    void dispatchApiRequest(NotificationEventType eventType, UUID apiRequestId) {
        var contextOpt = contextBuilder.buildApiRequest(eventType, apiRequestId);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping {} for unknown API request {}", eventType, apiRequestId);
            return;
        }
        deliver(eventType, contextOpt.get());
    }

    /** Dispatch a connector-scoped alert — OAuth2 token failure (AF-500 / #506), schema drift or
     *  an unhealthy connector (#895). Fans out to all active org channels; recipients are active org
     *  admins. {@code detail} is the finding count / last probe error, or null. */
    void dispatchApiConnector(NotificationEventType eventType, UUID connectorId, String detail) {
        dispatchApiConnector(eventType, connectorId, detail, null);
    }

    /** {@code autoAccepted} rides on {@code API_CONNECTOR_DRIFT} only (#1329). */
    void dispatchApiConnector(NotificationEventType eventType, UUID connectorId, String detail,
                              Boolean autoAccepted) {
        var contextOpt = contextBuilder.buildApiConnector(eventType, connectorId, detail, autoAccepted);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping {} for unknown connector {}", eventType, connectorId);
            return;
        }
        deliver(eventType, contextOpt.get());
    }

    /** Dispatch a deployment notification (#695) — non-query-backed; recipients resolved by the
     *  context builder (eligible reviewers for SUBMITTED, submitter for APPROVED/REJECTED, the
     *  granting approvers for OUTCOME_FAILED, org admins for BREAK_GLASS_EXECUTED). Fans out to
     *  all active org channels — deployment pipelines carry no review-plan channel binding. */
    void dispatchDeployment(NotificationEventType eventType, UUID deploymentRequestId,
                            DeploymentOutcome outcome, String decisionReason) {
        var contextOpt = contextBuilder.buildDeployment(eventType, deploymentRequestId, outcome,
                decisionReason);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping {} for unknown deployment request {}", eventType,
                    deploymentRequestId);
            return;
        }
        deliver(eventType, contextOpt.get());
    }

    /** Dispatch a schema-change promotion notification (#882) — non-query-backed; recipients
     *  resolved by the context builder (eligible reviewers for SUBMITTED, the promoter for
     *  APPLIED/FAILED). Fans out to all active org channels, like deployments. */
    void dispatchSchemaChangePromotion(NotificationEventType eventType, UUID promotionId) {
        var contextOpt = contextBuilder.buildSchemaChangePromotion(eventType, promotionId);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping {} for unknown schema change promotion {}", eventType, promotionId);
            return;
        }
        deliver(eventType, contextOpt.get());
    }

    /** Dispatch a {@code SCHEMA_DRIFT_DETECTED} notification (#882) to every
     *  {@code SCHEMA_CHANGE_MANAGE} holder, over all active org channels. */
    void dispatchSchemaDrift(SchemaDriftDetectedEvent event) {
        var contextOpt = contextBuilder.buildSchemaDrift(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping SCHEMA_DRIFT_DETECTED for unknown environment {}", event.environmentId());
            return;
        }
        deliver(NotificationEventType.SCHEMA_DRIFT_DETECTED, contextOpt.get());
    }

    /** Dispatch a {@code DATA_BUDGET_THRESHOLD_REACHED} / {@code DATA_BUDGET_EXHAUSTED}
     *  notification (#942) over all active org channels. */
    void dispatchDataBudget(DataBudgetThresholdCrossedEvent event) {
        var contextOpt = contextBuilder.buildDataBudget(event);
        if (contextOpt.isEmpty()) {
            log.debug("Skipping data-budget notification for budget {} — no active recipient",
                    event.budgetId());
            return;
        }
        deliver(contextOpt.get().eventType(), contextOpt.get());
    }

    private void deliver(NotificationEventType eventType, NotificationContext ctx) {
        var now = clock.instant();
        var plan = deliveryPlanner.plan(ctx, now);
        recordInAppNotifications(ctx, plan.inApp());
        var channels = resolveChannels(eventType, ctx);
        var emailCtx = ctx.withRecipients(queueHeldEmails(ctx, plan, channels, now));
        boolean nobodyWantsEmail = emailCtx.recipients().isEmpty()
                && ctx.recipients() != null && !ctx.recipients().isEmpty();
        boolean emailChannelDelivered = false;
        for (NotificationChannelEntity channel : channels) {
            var strategy = strategies.get(channel.getChannelType());
            if (strategy == null) {
                log.warn("No strategy registered for channel type {}", channel.getChannelType());
                continue;
            }
            boolean email = channel.getChannelType() == NotificationChannelType.EMAIL;
            if (email && nobodyWantsEmail) {
                continue;
            }
            try {
                strategy.deliver(email ? emailCtx : ctx, channel);
                if (email) {
                    emailChannelDelivered = true;
                }
            } catch (RuntimeException ex) {
                log.error("Failed to deliver {} via channel {} ({})",
                        eventType, channel.getId(), channel.getChannelType(), ex);
            }
        }
        maybeDeliverViaSystemSmtp(emailCtx, channels, emailChannelDelivered);
        sendSlackDirectMessages(ctx, plan.slackDm());
    }

    private void sendSlackDirectMessages(NotificationContext ctx, Set<UUID> recipientIds) {
        try {
            slackDirectMessageSender.send(ctx, recipientIds);
        } catch (RuntimeException ex) {
            log.error("Failed to send {} as Slack direct messages", ctx.eventType(), ex);
        }
    }

    /**
     * Queues the held emails and returns who is emailed now. Without a way to send this email there is
     * nothing to hold either: a digest must not mention what would never have been mailed.
     */
    private List<RecipientView> queueHeldEmails(NotificationContext ctx, DeliveryPlan plan,
                                                List<NotificationChannelEntity> channels, Instant now) {
        if (plan.emailHeld().isEmpty() || !EmailNotificationStrategy.hasTemplateFor(ctx)) {
            return plan.emailNow();
        }
        try {
            if (hasEmailChannel(channels) || systemEmailFallback.isConfigured(ctx.organizationId())) {
                digestQueue.enqueue(ctx, plan.emailHeld(), now);
            }
            return plan.emailNow();
        } catch (RuntimeException ex) {
            log.error("Could not queue {} held email(s) for {}; sending them now",
                    plan.emailHeld().size(), ctx.eventType(), ex);
            var recipients = new ArrayList<>(plan.emailNow());
            plan.emailHeld().forEach(held -> recipients.add(held.recipient()));
            return recipients;
        }
    }

    private static boolean hasEmailChannel(List<NotificationChannelEntity> channels) {
        return channels.stream().anyMatch(c -> c.getChannelType() == NotificationChannelType.EMAIL);
    }

    private void maybeDeliverViaSystemSmtp(NotificationContext ctx,
                                           List<NotificationChannelEntity> resolvedChannels,
                                           boolean emailChannelDelivered) {
        if (emailChannelDelivered) {
            return;
        }
        if (hasEmailChannel(resolvedChannels)) {
            return;
        }
        if (ctx.recipients().isEmpty()) {
            return;
        }
        if (!EmailNotificationStrategy.hasTemplateFor(ctx)) {
            return;
        }
        systemEmailFallback.deliverIfPossible(ctx);
    }

    private void recordInAppNotifications(NotificationContext ctx, Set<UUID> recipientIds) {
        if (ctx.eventType() == NotificationEventType.TEST) {
            return;
        }
        if (recipientIds.isEmpty()) {
            return;
        }
        try {
            userNotificationService.recordForUsers(
                    ctx.eventType(),
                    recipientIds,
                    ctx.organizationId(),
                    ctx.queryRequestId(),
                    ctx.apiRequestId(),
                    ctx.deploymentRequestId(),
                    ctx.schemaChangePromotionId(),
                    buildPayload(ctx));
        } catch (RuntimeException ex) {
            log.error("Failed to persist in-app notifications for event {} on query {}",
                    ctx.eventType(), ctx.queryRequestId(), ex);
        }
    }

    private String buildPayload(NotificationContext ctx) {
        ObjectNode payload = objectMapper.createObjectNode();
        if (ctx.queryRequestId() != null) {
            payload.put("query_id", ctx.queryRequestId().toString());
        }
        if (ctx.apiRequestId() != null) {
            payload.put("api_id", ctx.apiRequestId().toString());
        }
        if (ctx.deploymentRequestId() != null) {
            payload.put("deployment_id", ctx.deploymentRequestId().toString());
        }
        if (ctx.environmentName() != null) {
            payload.put("environment", ctx.environmentName());
        }
        if (ctx.deploymentVersion() != null) {
            payload.put("version", ctx.deploymentVersion());
        }
        if (ctx.deploymentOutcome() != null) {
            payload.put("outcome", ctx.deploymentOutcome().name());
        }
        // #1026: the bell does not depend on a configured channel, so it names the failed check.
        if (ctx.eventType() == NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED
                && ctx.deploymentDecisionReason() != null) {
            payload.put("verification_detail", ctx.deploymentDecisionReason());
        }
        if (ctx.schemaChangePromotionId() != null) {
            payload.put("schema_change_promotion_id", ctx.schemaChangePromotionId().toString());
        }
        if (ctx.schemaChangeSetName() != null) {
            payload.put("change_set", ctx.schemaChangeSetName());
        }
        if (ctx.schemaChangeStatus() != null) {
            payload.put("promotion_status", ctx.schemaChangeStatus());
        }
        if (ctx.driftNewFindingCount() != null) {
            payload.put("new_finding_count", ctx.driftNewFindingCount());
        }
        if (ctx.apiSchemaAutoAccepted() != null) {
            payload.put("auto_accepted", ctx.apiSchemaAutoAccepted());
        }
        if (ctx.datasourceName() != null) {
            payload.put("datasource", ctx.datasourceName());
        }
        // An attestation row has no target id, so the bell can name the campaign only from here.
        if (ctx.attestationCampaignName() != null) {
            payload.put("campaign", ctx.attestationCampaignName());
        }
        if (ctx.attestationDueAt() != null) {
            payload.put("due_at", ctx.attestationDueAt().toString());
        }
        // The digest's own numbers: without email delivery the inbox row is the only copy sent.
        if (ctx.digest() != null) {
            var digest = ctx.digest();
            payload.put("total_queries", digest.totalQueries());
            payload.put("pending_approvals", digest.pendingApprovals());
            payload.put("open_anomalies", digest.openAnomalies());
            payload.put("open_suggestions", digest.openSuggestions());
        }
        if (ctx.dataBudget() != null) {
            var budget = ctx.dataBudget();
            // #942: user_notifications has no datasource column — the bell reads it from here.
            if (ctx.datasourceId() != null) {
                payload.put("datasource_id", ctx.datasourceId().toString());
            }
            payload.put("budget", budget.budgetName());
            payload.put("used_percent", budget.usedPercent());
        }
        if (ctx.submitterEmail() != null) {
            payload.put("submitter", ctx.submitterEmail());
        }
        if (ctx.submitterDisplayName() != null) {
            payload.put("submitter_name", ctx.submitterDisplayName());
        }
        if (ctx.riskLevel() != null) {
            payload.put("risk_level", ctx.riskLevel().name());
        }
        if (ctx.reviewerDisplayName() != null) {
            payload.put("reviewer", ctx.reviewerDisplayName());
        }
        if (ctx.isApiConnectorEvent()) {
            // #895: the bell routes to the connector's settings page; the detail rides in the
            // reviewerComment slot (see NotificationContextBuilder.buildApiConnector).
            if (ctx.datasourceId() != null) {
                payload.put("connector_id", ctx.datasourceId().toString());
            }
            if (ctx.reviewerComment() != null) {
                payload.put("detail", ctx.reviewerComment());
            }
        } else if (ctx.reviewerComment() != null) {
            payload.put("reviewer_comment", ctx.reviewerComment());
        }
        if (ctx.executionStatus() != null) {
            payload.put("final_status", ctx.executionStatus().name());
        }
        if (ctx.executionRowsAffected() != null) {
            payload.put("rows_affected", ctx.executionRowsAffected());
        }
        if (ctx.exportClassifications() != null && !ctx.exportClassifications().isBlank()) {
            payload.put("export_classifications", ctx.exportClassifications());
        }
        if (ctx.exportFormat() != null) {
            payload.put("export_format", ctx.exportFormat());
        }
        return payload.toString();
    }

    private List<NotificationChannelEntity> resolveChannels(NotificationEventType eventType,
                                                            NotificationContext ctx) {
        if (eventType == NotificationEventType.WEEKLY_DIGEST) {
            // #1519: the digest is one user's own numbers. Only EMAIL channels qualify — they
            // address ctx.recipients(), i.e. the owner — never a shared chat channel or webhook.
            // Still never category-filtered (#1481); an organisation digest is a separate feature.
            return channelRepository.findAllByOrganizationIdAndActiveTrue(ctx.organizationId())
                    .stream()
                    .filter(c -> c.getChannelType() == NotificationChannelType.EMAIL)
                    .toList();
        }
        if (eventType == NotificationEventType.ERASURE_APPROVED) {
            // No channel, like an approved access request: the notice is the submitter's own.
            // The context names the request's datasource, so without this rule the datasource's
            // review-plan channels would receive it, as a message laid out for a query.
            return List.of();
        }
        if (eventType == NotificationEventType.AI_HIGH_RISK
                || eventType == NotificationEventType.ANOMALY_DETECTED
                || eventType == NotificationEventType.BREAK_GLASS_EXECUTED
                || eventType == NotificationEventType.ATTESTATION_CAMPAIGN_OPENED
                || eventType == NotificationEventType.GRANT_STALE
                || eventType == NotificationEventType.SENSITIVE_RESULT_EXPORTED
                || eventType == NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED
                // #895: connectors carry no review-plan channel binding either.
                || eventType == NotificationEventType.API_CONNECTOR_DRIFT
                || eventType == NotificationEventType.API_CONNECTOR_UNHEALTHY
                || eventType == NotificationEventType.API_CONNECTOR_BUDGET_EXCEEDED
                || eventType == NotificationEventType.API_CONNECTOR_SECRET_STALE
                // #695: deployment pipelines have no review-plan channel binding, so every
                // deployment event fans out org-wide. An event missing here would silently
                // deliver to zero channels (null datasourceId → empty plan-channel list).
                || eventType == NotificationEventType.DEPLOYMENT_SUBMITTED
                || eventType == NotificationEventType.DEPLOYMENT_APPROVED
                || eventType == NotificationEventType.DEPLOYMENT_REJECTED
                || eventType == NotificationEventType.DEPLOYMENT_OUTCOME_FAILED
                || eventType == NotificationEventType.DEPLOYMENT_BREAK_GLASS_EXECUTED
                || eventType == NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED
                // #985: the shared REVIEW_ESCALATED / REVIEW_NUDGE on a deployment carry the
                // pipeline in datasourceId, so they fan out org-wide like every deployment event.
                || ctx.deploymentRequestId() != null
                // #882: schema-change events carry the pipeline, not a datasource, in datasourceId
                // — a plan-channel lookup would find nothing, so they fan out org-wide too.
                || eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED
                || eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED
                || eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED
                || eventType == NotificationEventType.SCHEMA_DRIFT_DETECTED
                // #942: budgets are per user, not per review plan — advisory, org-wide.
                || eventType == NotificationEventType.DATA_BUDGET_THRESHOLD_REACHED
                || eventType == NotificationEventType.DATA_BUDGET_EXHAUSTED) {
            return channelRepository.findAllByOrganizationIdAndActiveTrue(ctx.organizationId());
        }
        var planChannels = lookupPlanChannelIds(ctx);
        if (planChannels.isEmpty()) {
            return List.of();
        }
        return channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(
                ctx.organizationId(), planChannels);
    }

    private List<UUID> lookupPlanChannelIds(NotificationContext ctx) {
        if (ctx.datasourceId() == null) {
            // The lookup throws for a null id. An event that gets here has no rule of its own in
            // resolveChannels.
            log.warn("{} names no datasource and has no channel rule, so it reaches no channel",
                    ctx.eventType());
            return List.of();
        }
        return contextBuilder.lookupPlanChannelIds(ctx.datasourceId());
    }
}
