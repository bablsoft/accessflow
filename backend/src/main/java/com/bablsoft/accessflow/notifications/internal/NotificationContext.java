package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Carries everything the channel strategies need to render a notification. Built once per event
 * and passed by reference to each strategy. {@code locale} is the BCP-47 code resolved from the
 * organization's default language and drives both subject-line resolution and Thymeleaf
 * {@code #{...}} lookups. {@code approvalTimeoutHours} is only populated for
 * {@link NotificationEventType#REVIEW_TIMEOUT} events.
 *
 * <p>The {@code anomaly*} fields are only populated for
 * {@link NotificationEventType#ANOMALY_DETECTED} (UBA, AF-383) — every query-backed field
 * ({@code queryRequestId}, {@code queryType}, SQL previews, {@code riskLevel}) is null in that case,
 * and the anomaly explanation is carried in {@code aiSummary}. The backward-compatible constructor
 * (without the anomaly fields) defaults them to null for the query/access notification paths.
 *
 * <p>{@code apiRequestId} is only populated for the {@code API_REQUEST_*} events (AF-500) and is
 * mutually exclusive with {@code queryRequestId} — an in-app notification references at most one of
 * a query request or an API request.
 *
 * <p>The {@code grant*} fields are only populated for {@link NotificationEventType#GRANT_STALE}
 * (#625). That event reuses {@code datasourceId}/{@code datasourceName} for the granted resource
 * (a datasource <em>or</em> an API connector — {@code grantResourceKind} says which) and
 * {@code submittedByUserId}/{@code submitterEmail} for the grant holder.
 * {@code grantDaysSinceLastUse} is null when the grant has never been used, which the templates
 * render differently from a large number of days.
 *
 * <p>The {@code export*} fields are only populated for
 * {@link NotificationEventType#SENSITIVE_RESULT_EXPORTED} (#626). That event reuses
 * {@code submittedByUserId}/{@code submitterEmail} for the <em>exporter</em> (who may not be the
 * query's submitter) and {@code executionRowsAffected} for the exported row count;
 * {@code exportClassifications} is the preformatted classification list (e.g. {@code "PCI, PHI"})
 * and {@code exportTrigger} is {@code "endpoint"} or {@code "email_attachment"}.
 *
 * <p>The {@code deployment*} fields are only populated for the {@code DEPLOYMENT_*} events (#695).
 * Those events reuse {@code datasourceId}/{@code datasourceName} for the pipeline,
 * {@code submittedByUserId}/{@code submitterEmail} for the submitter, and {@code justification}
 * for the submission (or break-glass) justification. {@code deploymentOutcome} is only set for
 * {@code DEPLOYMENT_OUTCOME_FAILED}; {@code deploymentDecisionReason} carries the decision
 * provenance ({@code "routing:&lt;policyId&gt;"}, {@code "freeze:&lt;windowId&gt;"},
 * {@code "review_timeout"}, or null for a reviewer verdict) — or, for
 * {@code DEPLOYMENT_VERIFICATION_FAILED} (#1026), the verification breach detail.
 *
 * <p>The {@code schemaChange*} fields are only populated for the {@code SCHEMA_CHANGE_PROMOTION_*}
 * events and {@code driftNewFindingCount} only for {@code SCHEMA_DRIFT_DETECTED} (#882). Both reuse
 * {@code datasourceId}/{@code datasourceName} for the pipeline and {@code environmentName} for the
 * environment; the promotion events reuse {@code submittedByUserId}/{@code submitterEmail} for the
 * promoter. {@code schemaChangeStatus} is the promotion status name, so a
 * {@code PARTIALLY_APPLIED} run can be told apart from a {@code FAILED} one, and
 * {@code schemaChangeErrorMessage} is the first failed statement's error.
 *
 * <p>{@code dataBudget} is only populated for the {@code DATA_BUDGET_*} events (#942) — see
 * {@link #isDataBudgetEvent()}.
 *
 * <p>{@code deployment} is only populated for the {@code DEPLOYMENT_*} events (#991) — the run
 * provenance and change-ticket inputs the ticketing channels render into a change ticket.
 *
 * <p>{@code apiSchemaAutoAccepted} is only populated for {@code API_CONNECTOR_DRIFT} (#1329): {@code true}
 * when the schema's auto-accept opt-in already made the drifted revision the governed catalog.
 *
 * <p>{@code emergencyAccess} is {@code true} only for the admin alert of a break-glass API call (#1482),
 * an {@code API_REQUEST_EXECUTED} whose event type does not tell it from an ordinary one. The query and
 * deployment break-glass alerts have event types of their own and leave it {@code false}.
 */
public record NotificationContext(
        NotificationEventType eventType,
        UUID organizationId,
        UUID queryRequestId,
        QueryType queryType,
        String fullSqlText,
        String sqlPreview200,
        String sqlPreview300,
        RiskLevel riskLevel,
        Integer riskScore,
        String aiSummary,
        UUID datasourceId,
        String datasourceName,
        UUID submittedByUserId,
        String submitterEmail,
        String submitterDisplayName,
        String justification,
        UUID reviewerUserId,
        String reviewerDisplayName,
        String reviewerComment,
        URI reviewUrl,
        List<RecipientView> recipients,
        Instant occurredAt,
        String locale,
        Integer approvalTimeoutHours,
        UUID anomalyId,
        String anomalyFeature,
        Double anomalyScore,
        Double anomalyObservedValue,
        Double anomalyBaselineMean,
        String anomalyUserLabel,
        WeeklyDigestData digest,
        UUID attestationCampaignId,
        String attestationCampaignName,
        Instant attestationDueAt,
        UUID apiRequestId,
        QueryStatus executionStatus,
        Long executionRowsAffected,
        Long executionDurationMs,
        GrantResourceKind grantResourceKind,
        Long grantDaysSinceLastUse,
        GrantUsageRecommendation grantRecommendation,
        String exportFormat,
        String exportClassifications,
        String exportTrigger,
        UUID deploymentRequestId,
        String environmentName,
        String deploymentVersion,
        DeploymentOutcome deploymentOutcome,
        String deploymentDecisionReason,
        UUID schemaChangePromotionId,
        String schemaChangeSetName,
        String schemaChangeStatus,
        String schemaChangeErrorMessage,
        Integer driftNewFindingCount,
        DataBudgetNotice dataBudget,
        DeploymentDetails deployment,
        Boolean apiSchemaAutoAccepted,
        boolean emergencyAccess) {

    /**
     * Deployment-only details (#991). {@code activeFreezeReason} is non-null exactly when a freeze
     * window is in effect for the target.
     */
    public record DeploymentDetails(String commitSha, String artifactRef, String runUrl,
                                    boolean changeTicketRequired, String activeFreezeReason) {
    }

    /** The same notification for other recipients. */
    NotificationContext withRecipients(List<RecipientView> recipients) {
        return new NotificationContext(eventType, organizationId, queryRequestId, queryType, fullSqlText,
                sqlPreview200, sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification, reviewerUserId,
                reviewerDisplayName, reviewerComment, reviewUrl, recipients, occurredAt, locale,
                approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore, anomalyObservedValue,
                anomalyBaselineMean, anomalyUserLabel, digest, attestationCampaignId,
                attestationCampaignName, attestationDueAt, apiRequestId, executionStatus,
                executionRowsAffected, executionDurationMs, grantResourceKind, grantDaysSinceLastUse,
                grantRecommendation, exportFormat, exportClassifications, exportTrigger,
                deploymentRequestId, environmentName, deploymentVersion, deploymentOutcome,
                deploymentDecisionReason, schemaChangePromotionId, schemaChangeSetName, schemaChangeStatus,
                schemaChangeErrorMessage, driftNewFindingCount, dataBudget, deployment,
                apiSchemaAutoAccepted, emergencyAccess);
    }

    /**
     * The connector-scoped API-governance events (#895). They carry the connector id in
     * {@code datasourceId}, its name in {@code datasourceName} and the event detail (finding count
     * or last probe error; spend / budget since #973) in {@code reviewerComment}.
     */
    public boolean isApiConnectorEvent() {
        return eventType == NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED
                || eventType == NotificationEventType.API_CONNECTOR_DRIFT
                || eventType == NotificationEventType.API_CONNECTOR_UNHEALTHY
                || eventType == NotificationEventType.API_CONNECTOR_BUDGET_EXCEEDED
                || eventType == NotificationEventType.API_CONNECTOR_SECRET_STALE;
    }

    /**
     * True for the #942 data-budget events. They reuse {@code datasourceId}/{@code datasourceName}
     * for the budgeted datasource and the {@code submitter*} fields for the user whose budget it
     * is; everything budget-specific rides in {@code dataBudget}.
     */
    public boolean isDataBudgetEvent() {
        return eventType == NotificationEventType.DATA_BUDGET_THRESHOLD_REACHED
                || eventType == NotificationEventType.DATA_BUDGET_EXHAUSTED;
    }

    /**
     * Compatibility constructor without the #1329 auto-accept flag and the #1482 emergency-access flag —
     * every path but {@code API_CONNECTOR_DRIFT} and {@code API_REQUEST_*}.
     */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation,
            String exportFormat,
            String exportClassifications,
            String exportTrigger,
            UUID deploymentRequestId,
            String environmentName,
            String deploymentVersion,
            DeploymentOutcome deploymentOutcome,
            String deploymentDecisionReason,
            UUID schemaChangePromotionId,
            String schemaChangeSetName,
            String schemaChangeStatus,
            String schemaChangeErrorMessage,
            Integer driftNewFindingCount,
            DataBudgetNotice dataBudget,
            DeploymentDetails deployment) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200, sqlPreview300,
                riskLevel, riskScore, aiSummary, datasourceId, datasourceName, submittedByUserId, submitterEmail,
                submitterDisplayName, justification, reviewerUserId, reviewerDisplayName, reviewerComment,
                reviewUrl, recipients, occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature,
                anomalyScore, anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId, executionStatus,
                executionRowsAffected, executionDurationMs, grantResourceKind, grantDaysSinceLastUse,
                grantRecommendation, exportFormat, exportClassifications, exportTrigger, deploymentRequestId,
                environmentName, deploymentVersion, deploymentOutcome, deploymentDecisionReason,
                schemaChangePromotionId, schemaChangeSetName, schemaChangeStatus, schemaChangeErrorMessage,
                driftNewFindingCount, dataBudget, deployment, null, false);
    }

    /** Compatibility constructor without the #991 deployment details — every other path. */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation,
            String exportFormat,
            String exportClassifications,
            String exportTrigger,
            UUID deploymentRequestId,
            String environmentName,
            String deploymentVersion,
            DeploymentOutcome deploymentOutcome,
            String deploymentDecisionReason,
            UUID schemaChangePromotionId,
            String schemaChangeSetName,
            String schemaChangeStatus,
            String schemaChangeErrorMessage,
            Integer driftNewFindingCount,
            DataBudgetNotice dataBudget) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, grantResourceKind,
                grantDaysSinceLastUse, grantRecommendation, exportFormat, exportClassifications,
                exportTrigger, deploymentRequestId, environmentName, deploymentVersion,
                deploymentOutcome, deploymentDecisionReason, schemaChangePromotionId,
                schemaChangeSetName, schemaChangeStatus, schemaChangeErrorMessage,
                driftNewFindingCount, dataBudget, null);
    }

    /** Compatibility constructor without the #942 data-budget notice — every other path. */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation,
            String exportFormat,
            String exportClassifications,
            String exportTrigger,
            UUID deploymentRequestId,
            String environmentName,
            String deploymentVersion,
            DeploymentOutcome deploymentOutcome,
            String deploymentDecisionReason,
            UUID schemaChangePromotionId,
            String schemaChangeSetName,
            String schemaChangeStatus,
            String schemaChangeErrorMessage,
            Integer driftNewFindingCount) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, grantResourceKind,
                grantDaysSinceLastUse, grantRecommendation, exportFormat, exportClassifications,
                exportTrigger, deploymentRequestId, environmentName, deploymentVersion,
                deploymentOutcome, deploymentDecisionReason, schemaChangePromotionId,
                schemaChangeSetName, schemaChangeStatus, schemaChangeErrorMessage,
                driftNewFindingCount, null);
    }

    /**
     * True for the #882 schema-change events, which render their own field set — "Datasource"
     * would mislabel the pipeline they carry in {@code datasourceName}.
     */
    public boolean isSchemaChangeEvent() {
        return eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED
                || eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED
                || eventType == NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED
                || eventType == NotificationEventType.SCHEMA_DRIFT_DETECTED;
    }

    /** Compatibility constructor without the #882 schema-change fields — every other path. */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation,
            String exportFormat,
            String exportClassifications,
            String exportTrigger,
            UUID deploymentRequestId,
            String environmentName,
            String deploymentVersion,
            DeploymentOutcome deploymentOutcome,
            String deploymentDecisionReason) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, grantResourceKind,
                grantDaysSinceLastUse, grantRecommendation, exportFormat, exportClassifications,
                exportTrigger, deploymentRequestId, environmentName, deploymentVersion,
                deploymentOutcome, deploymentDecisionReason,
                null, null, null, null, null);
    }

    /** Compatibility constructor without the #695 deployment fields — every non-deployment path. */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation,
            String exportFormat,
            String exportClassifications,
            String exportTrigger) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, grantResourceKind,
                grantDaysSinceLastUse, grantRecommendation, exportFormat, exportClassifications,
                exportTrigger, null, null, null, null, null);
    }

    /**
     * Compatibility constructor without the #626 result-export fields — every path other than
     * {@code SENSITIVE_RESULT_EXPORTED}.
     */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs,
            GrantResourceKind grantResourceKind,
            Long grantDaysSinceLastUse,
            GrantUsageRecommendation grantRecommendation) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, grantResourceKind,
                grantDaysSinceLastUse, grantRecommendation, null, null, null);
    }

    /**
     * Compatibility constructor without the #625 grant-staleness fields — every path other than
     * {@code GRANT_STALE}.
     */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId,
            QueryStatus executionStatus,
            Long executionRowsAffected,
            Long executionDurationMs) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                executionStatus, executionRowsAffected, executionDurationMs, null, null, null);
    }

    /** Compatibility constructor without the #627 execution-outcome fields. */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest,
            UUID attestationCampaignId,
            String attestationCampaignName,
            Instant attestationDueAt,
            UUID apiRequestId) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                attestationCampaignId, attestationCampaignName, attestationDueAt, apiRequestId,
                null, null, null);
    }

    /** Backward-compatible constructor for the query / access notification paths (no anomaly fields). */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** Compatibility constructor for the anomaly / weekly-digest paths (no attestation fields). */
    public NotificationContext(
            NotificationEventType eventType,
            UUID organizationId,
            UUID queryRequestId,
            QueryType queryType,
            String fullSqlText,
            String sqlPreview200,
            String sqlPreview300,
            RiskLevel riskLevel,
            Integer riskScore,
            String aiSummary,
            UUID datasourceId,
            String datasourceName,
            UUID submittedByUserId,
            String submitterEmail,
            String submitterDisplayName,
            String justification,
            UUID reviewerUserId,
            String reviewerDisplayName,
            String reviewerComment,
            URI reviewUrl,
            List<RecipientView> recipients,
            Instant occurredAt,
            String locale,
            Integer approvalTimeoutHours,
            UUID anomalyId,
            String anomalyFeature,
            Double anomalyScore,
            Double anomalyObservedValue,
            Double anomalyBaselineMean,
            String anomalyUserLabel,
            WeeklyDigestData digest) {
        this(eventType, organizationId, queryRequestId, queryType, fullSqlText, sqlPreview200,
                sqlPreview300, riskLevel, riskScore, aiSummary, datasourceId, datasourceName,
                submittedByUserId, submitterEmail, submitterDisplayName, justification,
                reviewerUserId, reviewerDisplayName, reviewerComment, reviewUrl, recipients,
                occurredAt, locale, approvalTimeoutHours, anomalyId, anomalyFeature, anomalyScore,
                anomalyObservedValue, anomalyBaselineMean, anomalyUserLabel, digest,
                null, null, null, null);
    }
}
