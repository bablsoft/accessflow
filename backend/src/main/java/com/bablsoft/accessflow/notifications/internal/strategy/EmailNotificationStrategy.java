package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.compliance.api.ExportDecision;
import com.bablsoft.accessflow.compliance.api.ResultExportGovernanceService;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.RecipientView;
import com.bablsoft.accessflow.notifications.internal.codec.ChannelConfigCodec;
import com.bablsoft.accessflow.notifications.internal.codec.EmailChannelConfig;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Properties;

@Component
@RequiredArgsConstructor
@Slf4j
public class EmailNotificationStrategy implements NotificationChannelStrategy {

    private final ChannelConfigCodec codec;
    private final SpringTemplateEngine templateEngine;
    private final MailSenderFactory mailSenderFactory;
    private final MessageSource messageSource;
    private final QueryResultCsvRenderer queryResultCsvRenderer;
    private final ResultExportGovernanceService resultExportGovernanceService;
    private final Clock clock;

    @Override
    public NotificationChannelType supports() {
        return NotificationChannelType.EMAIL;
    }

    @Override
    public void deliver(NotificationContext ctx, NotificationChannelEntity channel) {
        if (ctx.recipients() == null || ctx.recipients().isEmpty()) {
            log.debug("Skipping email delivery for {} on query {} — no recipients",
                    ctx.eventType(), ctx.queryRequestId());
            return;
        }
        if (templateName(ctx.eventType()) == null) {
            log.debug("No email template for event {}; skipping delivery", ctx.eventType());
            return;
        }
        deliverInternal(ctx, codec.decodeEmail(channel.getConfigJson()));
    }

    /**
     * Render and send the configured event template using the given SMTP config. Shared by the
     * per-channel path and the system-SMTP fallback so behaviour is identical regardless of source.
     */
    public void deliverInternal(NotificationContext ctx, EmailChannelConfig config) {
        if (ctx.recipients() == null || ctx.recipients().isEmpty()) {
            log.debug("Skipping email delivery for {} on query {} — no recipients",
                    ctx.eventType(), ctx.queryRequestId());
            return;
        }
        var template = templateName(ctx.eventType());
        if (template == null || !queryShapedTemplateFits(ctx)) {
            log.debug("No email template for event {} on this request kind; skipping delivery",
                    ctx.eventType());
            return;
        }
        var sender = mailSenderFactory.create(config);
        var subject = subjectFor(ctx);
        for (RecipientView recipient : ctx.recipients()) {
            var governed = resolveAttachment(ctx, recipient);
            var html = renderHtml(template, ctx, governed != null);
            sendOne(sender, config, recipient.email(), subject, html,
                    governed != null ? governed.csv() : null);
            if (governed != null) {
                // Only after a successful send: the RESULT_EXPORTED audit row records that the
                // data actually left, attributed to the recipient (#626).
                resultExportGovernanceService.recordAttachmentExport(ctx.organizationId(),
                        ctx.queryRequestId(), recipient.userId(), recipient.email(),
                        governed.decision(), governed.csv().rowCount(),
                        governed.csv().truncated());
            }
        }
    }

    private record GovernedAttachment(QueryResultCsvRenderer.Csv csv, ExportDecision decision) {
    }

    /**
     * The results-CSV attachment for a successful recurring occurrence (#627); {@code null} for
     * every other event, for failed occurrences, and for occurrences with no stored result
     * (non-SELECT). The stored rows are post-mask, so nothing the in-app table would redact can
     * leak into the attachment. Since #626 the attachment is governed per recipient by the
     * datasource's export policies: a DENY decision suppresses the attachment (the email still
     * delivers — the recipient can view results in-app, where the same policy governs the export
     * button), a row cap truncates it, and WATERMARK/ROW_CAP stamp it.
     */
    private GovernedAttachment resolveAttachment(NotificationContext ctx, RecipientView recipient) {
        if (ctx.eventType() != NotificationEventType.QUERY_EXECUTED
                || ctx.executionStatus() != com.bablsoft.accessflow.core.api.QueryStatus.EXECUTED
                || ctx.queryRequestId() == null) {
            return null;
        }
        var decision = resultExportGovernanceService.decide(ctx.organizationId(),
                ctx.queryRequestId(), recipient.userId());
        if (!decision.allowed()) {
            log.info("Suppressing results attachment for query {} to {} — export denied by policy",
                    ctx.queryRequestId(), recipient.userId());
            return null;
        }
        return queryResultCsvRenderer
                .render(ctx.queryRequestId(), decision, recipient.email(), Instant.now(clock))
                .map(csv -> new GovernedAttachment(csv, decision))
                .orElse(null);
    }

    /**
     * Returns true if the event type has an email template configured. Used by the
     * dispatcher to decide whether to attempt a system-SMTP fallback for an event.
     */
    public static boolean hasTemplateFor(NotificationEventType eventType) {
        return templateName(eventType) != null;
    }

    /**
     * Whether this specific context should produce an email. Distinct from the by-event check
     * because {@code REVIEW_ESCALATED} / {@code REVIEW_NUDGE} (#622) are the first event types
     * shared between queries and API requests: they carry an email template on the query path, but
     * API-request events deliver in-app and over chat only (AF-500). Without this the recipient
     * would get a query-shaped mail with an empty SQL-preview block and "Query type: —", because
     * {@code buildApiRequest} has no SQL to put there. Deployment reviews (#985) reuse the same two
     * types and are excluded for the same reason; the deployment events with their own templates
     * still mail.
     */
    public static boolean hasTemplateFor(NotificationContext ctx) {
        return queryShapedTemplateFits(ctx) && hasTemplateFor(ctx.eventType());
    }

    private static boolean queryShapedTemplateFits(NotificationContext ctx) {
        if (ctx.apiRequestId() != null) {
            return false;
        }
        var sharedReviewReminder = ctx.eventType() == NotificationEventType.REVIEW_ESCALATED
                || ctx.eventType() == NotificationEventType.REVIEW_NUDGE;
        return !(sharedReviewReminder && ctx.deploymentRequestId() != null);
    }

    @Override
    public void sendTest(NotificationChannelEntity channel, String optionalEmailOverride) {
        var config = codec.decodeEmail(channel.getConfigJson());
        var sender = mailSenderFactory.create(config);
        var to = (optionalEmailOverride != null && !optionalEmailOverride.isBlank())
                ? optionalEmailOverride
                : config.fromAddress();
        sendOne(sender, config, to, "AccessFlow notification test",
                "<p>This is a test message from AccessFlow.</p>", null);
    }

    /**
     * Send one user the summary of their held emails (#1485). It never carries an attachment: a query
     * result leaves only with an immediate email, where the export policies are applied.
     */
    public void sendDigest(EmailChannelConfig config, RecipientView recipient, String subject,
                           String html) {
        sendOne(mailSenderFactory.create(config), config, recipient.email(), subject, html, null);
    }

    private void sendOne(JavaMailSender sender, EmailChannelConfig config, String to,
                         String subject, String html, QueryResultCsvRenderer.Csv attachment) {
        if (to == null || to.isBlank()) {
            return;
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(buildFrom(config));
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(html, true);
            if (attachment != null) {
                helper.addAttachment(attachment.filename(),
                        new org.springframework.core.io.ByteArrayResource(attachment.content()),
                        "text/csv");
            }
            sender.send(message);
        } catch (MessagingException | UnsupportedEncodingException ex) {
            throw new NotificationDeliveryException("Email composition failed", ex);
        } catch (RuntimeException ex) {
            throw new NotificationDeliveryException("Email delivery failed", ex);
        }
    }

    private InternetAddress buildFrom(EmailChannelConfig config) throws UnsupportedEncodingException {
        if (config.fromName() != null && !config.fromName().isBlank()) {
            return new InternetAddress(config.fromAddress(), config.fromName(),
                    StandardCharsets.UTF_8.name());
        }
        try {
            return new InternetAddress(config.fromAddress());
        } catch (jakarta.mail.internet.AddressException ex) {
            throw new NotificationDeliveryException(
                    "Invalid from address: " + config.fromAddress(), ex);
        }
    }

    private String renderHtml(String template, NotificationContext ctx) {
        return renderHtml(template, ctx, false);
    }

    private String renderHtml(String template, NotificationContext ctx, boolean resultsAttached) {
        var context = new Context(resolveLocale(ctx));
        context.setVariable("executionStatus", ctx.executionStatus());
        context.setVariable("executionRowsAffected", ctx.executionRowsAffected());
        context.setVariable("executionDurationMs", ctx.executionDurationMs());
        context.setVariable("resultsAttached", resultsAttached);
        context.setVariable("eventType", ctx.eventType());
        context.setVariable("queryRequestId", ctx.queryRequestId());
        context.setVariable("queryType", ctx.queryType());
        context.setVariable("sqlPreview", ctx.sqlPreview200());
        context.setVariable("riskLevel", ctx.riskLevel());
        context.setVariable("riskScore", ctx.riskScore());
        context.setVariable("aiSummary", ctx.aiSummary());
        context.setVariable("datasourceName", ctx.datasourceName());
        context.setVariable("submitterEmail", ctx.submitterEmail());
        context.setVariable("submitterDisplayName", ctx.submitterDisplayName());
        context.setVariable("reviewerDisplayName", ctx.reviewerDisplayName());
        context.setVariable("reviewerComment", ctx.reviewerComment());
        context.setVariable("approvalTimeoutHours", ctx.approvalTimeoutHours());
        context.setVariable("reviewUrl",
                ctx.reviewUrl() != null ? ctx.reviewUrl().toString() : null);
        context.setVariable("anomalyFeature", ctx.anomalyFeature());
        context.setVariable("anomalyScore", ctx.anomalyScore());
        context.setVariable("anomalyObservedValue", ctx.anomalyObservedValue());
        context.setVariable("anomalyBaselineMean", ctx.anomalyBaselineMean());
        context.setVariable("anomalyUserLabel", ctx.anomalyUserLabel());
        var digest = ctx.digest();
        context.setVariable("digestWeekStart", digest != null ? digest.weekStart() : null);
        context.setVariable("digestWeekEnd", digest != null ? digest.weekEnd() : null);
        context.setVariable("digestTotalQueries", digest != null ? digest.totalQueries() : null);
        context.setVariable("digestPendingApprovals", digest != null ? digest.pendingApprovals() : null);
        context.setVariable("digestOpenAnomalies", digest != null ? digest.openAnomalies() : null);
        context.setVariable("digestOpenSuggestions", digest != null ? digest.openSuggestions() : null);
        context.setVariable("dashboardUrl",
                ctx.reviewUrl() != null ? ctx.reviewUrl().toString() : null);
        context.setVariable("grantResourceKind",
                ctx.grantResourceKind() != null ? ctx.grantResourceKind().name() : null);
        context.setVariable("grantDaysSinceLastUse", ctx.grantDaysSinceLastUse());
        context.setVariable("grantRecommendation",
                ctx.grantRecommendation() != null ? ctx.grantRecommendation().name() : null);
        context.setVariable("attestationCampaignName", ctx.attestationCampaignName());
        context.setVariable("attestationDueAt", ctx.attestationDueAt());
        context.setVariable("attestationUrl",
                ctx.reviewUrl() != null ? ctx.reviewUrl().toString() : null);
        context.setVariable("apiSchemaAutoAccepted", Boolean.TRUE.equals(ctx.apiSchemaAutoAccepted()));
        context.setVariable("exportFormat", ctx.exportFormat());
        context.setVariable("exportClassifications", ctx.exportClassifications());
        context.setVariable("exportTrigger", ctx.exportTrigger());
        context.setVariable("deploymentRequestId", ctx.deploymentRequestId());
        context.setVariable("environmentName", ctx.environmentName());
        context.setVariable("deploymentVersion", ctx.deploymentVersion());
        context.setVariable("deploymentOutcome",
                ctx.deploymentOutcome() != null ? ctx.deploymentOutcome().name() : null);
        context.setVariable("deploymentDecisionReason", ctx.deploymentDecisionReason());
        context.setVariable("justification", ctx.justification());
        context.setVariable("schemaChangeSetName", ctx.schemaChangeSetName());
        context.setVariable("schemaChangeStatus", ctx.schemaChangeStatus());
        context.setVariable("schemaChangeErrorMessage", ctx.schemaChangeErrorMessage());
        context.setVariable("driftNewFindingCount", ctx.driftNewFindingCount());
        var budget = ctx.dataBudget();
        context.setVariable("dataBudgetName", budget != null ? budget.budgetName() : null);
        context.setVariable("dataBudgetUsedPercent", budget != null ? budget.usedPercent() : null);
        context.setVariable("dataBudgetWarnThresholdPercent",
                budget != null ? budget.warnThresholdPercent() : null);
        context.setVariable("dataBudgetUsedRows", budget != null ? budget.usedRows() : null);
        context.setVariable("dataBudgetMaxRows", budget != null ? budget.maxRows() : null);
        context.setVariable("dataBudgetBytesUsage", budget != null ? budget.bytesUsage() : null);
        context.setVariable("dataBudgetWindowUnit", budget != null ? budget.windowUnit() : null);
        context.setVariable("dataBudgetWindowValue", budget != null ? budget.windowValue() : null);
        context.setVariable("dataBudgetBreachAction",
                budget != null && budget.breachAction() != null ? budget.breachAction().name() : null);
        return templateEngine.process(template, context);
    }

    static String templateName(NotificationEventType eventType) {
        return switch (eventType) {
            case QUERY_SUBMITTED -> "email/query-ready-for-review";
            case QUERY_APPROVED -> "email/query-approved";
            case QUERY_REJECTED -> "email/query-rejected";
            case QUERY_ESCALATED -> "email/query-escalated";
            case REVIEW_ESCALATED -> "email/review-escalated";
            case REVIEW_NUDGE -> "email/review-nudge";
            // #1365: the same request, now in front of the next stage — only the subject differs.
            case REVIEW_STAGE_ADVANCED -> "email/query-ready-for-review";
            // #627: recurring occurrence result delivery (successful runs carry a results.csv).
            case QUERY_EXECUTED -> "email/query-executed";
            case REVIEW_TIMEOUT -> "email/query-review-timeout";
            case AI_HIGH_RISK -> "email/query-ready-for-review";
            case ANOMALY_DETECTED -> "email/anomaly-detected";
            case BREAK_GLASS_EXECUTED -> "email/break-glass-executed";
            case WEEKLY_DIGEST -> "email/weekly-digest";
            case ATTESTATION_CAMPAIGN_OPENED -> "email/attestation-campaign-opened";
            // #625: staleness nudge to org admins.
            case GRANT_STALE -> "email/grant-stale";
            // #626: sensitive result export oversight to org admins.
            case SENSITIVE_RESULT_EXPORTED -> "email/sensitive-result-exported";
            // A connector whose OAuth2 token keeps failing is effectively down — alert admins by email.
            case API_CONNECTOR_OAUTH2_TOKEN_FAILED -> "email/api-connector-token-failed";
            // #895: schema drift and an unhealthy connector — org admins.
            case API_CONNECTOR_DRIFT -> "email/api-connector-drift";
            case API_CONNECTOR_UNHEALTHY -> "email/api-connector-unhealthy";
            case API_CONNECTOR_BUDGET_EXCEEDED -> "email/api-connector-budget-exceeded";
            case API_CONNECTOR_SECRET_STALE -> "email/api-connector-secret-stale";
            // #695: deployment governance — unlike API requests, deployment events do email.
            case DEPLOYMENT_SUBMITTED -> "email/deployment-pending-review";
            case DEPLOYMENT_APPROVED -> "email/deployment-approved";
            case DEPLOYMENT_REJECTED -> "email/deployment-rejected";
            case DEPLOYMENT_OUTCOME_FAILED -> "email/deployment-outcome-failed";
            case DEPLOYMENT_BREAK_GLASS_EXECUTED -> "email/deployment-break-glass-executed";
            case DEPLOYMENT_VERIFICATION_FAILED -> "email/deployment-verification-failed";
            // #882: schema-change promotions and drift.
            case SCHEMA_CHANGE_PROMOTION_SUBMITTED -> "email/schema-change-promotion-submitted";
            case SCHEMA_CHANGE_PROMOTION_APPLIED -> "email/schema-change-promotion-applied";
            case SCHEMA_CHANGE_PROMOTION_FAILED -> "email/schema-change-promotion-failed";
            case SCHEMA_DRIFT_DETECTED -> "email/schema-drift-detected";
            // #942: data budgets — the user, and on exhaustion the budget managers.
            case DATA_BUDGET_THRESHOLD_REACHED -> "email/data-budget-threshold-reached";
            case DATA_BUDGET_EXHAUSTED -> "email/data-budget-exhausted";
            // Access (JIT) events are delivered as in-app notifications by AccessNotificationListener,
            // not through the channel-strategy email path — no email template.
            // API-request events (AF-500) deliver as in-app + chat notifications, not email.
            case TEST, ACCESS_REQUEST_SUBMITTED, ACCESS_REQUEST_APPROVED, ACCESS_REQUEST_REJECTED,
                 ACCESS_GRANT_EXPIRED, ACCESS_GRANT_REVOKED, API_REQUEST_SUBMITTED, API_REQUEST_APPROVED,
                 API_REQUEST_EXECUTED, API_REQUEST_FAILED, ERASURE_APPROVED -> null;
        };
    }

    /** The localized subject line of the email for this notification. */
    public String subjectFor(NotificationContext ctx) {
        var key = subjectKey(ctx.eventType());
        var args = switch (ctx.eventType()) {
            case TEST -> null;
            case ATTESTATION_CAMPAIGN_OPENED -> new Object[]{ctx.attestationCampaignName()};
            // #625: the resource name rides in datasourceName for both grant kinds, so the
            // default below is already correct — spelled out so the choice is deliberate
            // rather than an accident of this switch having a default branch.
            case GRANT_STALE -> new Object[]{ctx.datasourceName()};
            // #626: subject carries the datasource — same as the default, spelled out so the
            // silent default is a deliberate choice.
            case SENSITIVE_RESULT_EXPORTED -> new Object[]{ctx.datasourceName()};
            // #622: same shape as the default, spelled out so this switch's silent default is a
            // deliberate choice for these two rather than something nobody looked at.
            case REVIEW_ESCALATED, REVIEW_NUDGE, REVIEW_STAGE_ADVANCED ->
                    new Object[]{ctx.datasourceName()};
            // #695: the pipeline name rides in datasourceName; the version is the second argument.
            // Spelled out — this switch has a silent default and would otherwise pass only the
            // pipeline, leaving "{1}" unfilled in every deployment subject.
            case DEPLOYMENT_SUBMITTED, DEPLOYMENT_APPROVED, DEPLOYMENT_REJECTED,
                 DEPLOYMENT_OUTCOME_FAILED, DEPLOYMENT_BREAK_GLASS_EXECUTED,
                 DEPLOYMENT_VERIFICATION_FAILED ->
                    new Object[]{ctx.datasourceName(), ctx.deploymentVersion()};
            // #882: "{0} → {1}" is the change set and the environment it was promoted to. Spelled
            // out — the silent default would pass the pipeline where the change set belongs.
            case SCHEMA_CHANGE_PROMOTION_SUBMITTED, SCHEMA_CHANGE_PROMOTION_APPLIED,
                 SCHEMA_CHANGE_PROMOTION_FAILED ->
                    new Object[]{ctx.schemaChangeSetName(), ctx.environmentName()};
            // #882: pipeline, environment, and how many findings the scan opened.
            case SCHEMA_DRIFT_DETECTED -> new Object[]{ctx.datasourceName(), ctx.environmentName(),
                    ctx.driftNewFindingCount()};
            // #942: "{0} on {1}" is the budget and the datasource; the warning adds the percent.
            case DATA_BUDGET_THRESHOLD_REACHED, DATA_BUDGET_EXHAUSTED -> new Object[]{
                    ctx.dataBudget() != null ? ctx.dataBudget().budgetName() : null,
                    ctx.datasourceName(),
                    ctx.dataBudget() != null ? ctx.dataBudget().usedPercent() : null};
            // #895: "{0}" is the connector, "{1}" the drift finding count. Unhealthy needs only the
            // connector — the probe error is too long for a subject and goes in the body.
            case API_CONNECTOR_DRIFT -> new Object[]{ctx.datasourceName(), ctx.reviewerComment()};
            default -> new Object[]{ctx.datasourceName()};
        };
        return messageSource.getMessage(key, args, resolveLocale(ctx));
    }

    private static String subjectKey(NotificationEventType eventType) {
        return switch (eventType) {
            case QUERY_SUBMITTED -> "notification.email.subject.query_submitted";
            case QUERY_APPROVED -> "notification.email.subject.query_approved";
            case QUERY_REJECTED -> "notification.email.subject.query_rejected";
            case QUERY_ESCALATED -> "notification.email.subject.query_escalated";
            case REVIEW_ESCALATED -> "notification.email.subject.review_escalated";
            case REVIEW_NUDGE -> "notification.email.subject.review_nudge";
            case REVIEW_STAGE_ADVANCED -> "notification.email.subject.review_stage_advanced";
            case QUERY_EXECUTED -> "notification.email.subject.query_executed";
            case REVIEW_TIMEOUT -> "notification.email.subject.review_timeout";
            case AI_HIGH_RISK -> "notification.email.subject.ai_high_risk";
            case ANOMALY_DETECTED -> "notification.email.subject.anomaly_detected";
            case BREAK_GLASS_EXECUTED -> "notification.email.subject.break_glass_executed";
            case WEEKLY_DIGEST -> "notification.email.subject.weekly_digest";
            case ATTESTATION_CAMPAIGN_OPENED ->
                    "notification.email.subject.attestation_campaign_opened";
            case GRANT_STALE -> "notification.email.subject.grant_stale";
            case SENSITIVE_RESULT_EXPORTED ->
                    "notification.email.subject.sensitive_result_exported";
            case API_CONNECTOR_OAUTH2_TOKEN_FAILED ->
                    "notification.email.subject.api_connector_token_failed";
            case API_CONNECTOR_DRIFT -> "notification.email.subject.api_connector_drift";
            case API_CONNECTOR_UNHEALTHY -> "notification.email.subject.api_connector_unhealthy";
            case API_CONNECTOR_BUDGET_EXCEEDED -> "notification.email.subject.api_connector_budget_exceeded";
            case API_CONNECTOR_SECRET_STALE -> "notification.email.subject.api_connector_secret_stale";
            case DEPLOYMENT_SUBMITTED -> "notification.email.subject.deployment_submitted";
            case DEPLOYMENT_APPROVED -> "notification.email.subject.deployment_approved";
            case DEPLOYMENT_REJECTED -> "notification.email.subject.deployment_rejected";
            case DEPLOYMENT_OUTCOME_FAILED ->
                    "notification.email.subject.deployment_outcome_failed";
            case DEPLOYMENT_BREAK_GLASS_EXECUTED ->
                    "notification.email.subject.deployment_break_glass_executed";
            case DEPLOYMENT_VERIFICATION_FAILED ->
                    "notification.email.subject.deployment_verification_failed";
            case SCHEMA_CHANGE_PROMOTION_SUBMITTED ->
                    "notification.email.subject.schema_change_promotion_submitted";
            case SCHEMA_CHANGE_PROMOTION_APPLIED ->
                    "notification.email.subject.schema_change_promotion_applied";
            case SCHEMA_CHANGE_PROMOTION_FAILED ->
                    "notification.email.subject.schema_change_promotion_failed";
            case SCHEMA_DRIFT_DETECTED -> "notification.email.subject.schema_drift_detected";
            case DATA_BUDGET_THRESHOLD_REACHED ->
                    "notification.email.subject.data_budget_threshold_reached";
            case DATA_BUDGET_EXHAUSTED -> "notification.email.subject.data_budget_exhausted";
            // Unreachable for access events (no email template); kept for switch exhaustiveness.
            case TEST, ACCESS_REQUEST_SUBMITTED, ACCESS_REQUEST_APPROVED, ACCESS_REQUEST_REJECTED,
                 ACCESS_GRANT_EXPIRED, ACCESS_GRANT_REVOKED, API_REQUEST_SUBMITTED, API_REQUEST_APPROVED,
                 API_REQUEST_EXECUTED, API_REQUEST_FAILED, ERASURE_APPROVED ->
                    "notification.email.subject.test";
        };
    }

    private static Locale resolveLocale(NotificationContext ctx) {
        if (ctx.locale() == null || ctx.locale().isBlank()) {
            return Locale.ENGLISH;
        }
        return Locale.forLanguageTag(ctx.locale());
    }

    /**
     * Seam for tests: produces a {@link JavaMailSender} from a per-channel SMTP config.
     */
    @Component
    public static class MailSenderFactory {

        public JavaMailSender create(EmailChannelConfig config) {
            var sender = new JavaMailSenderImpl();
            sender.setHost(config.smtpHost());
            sender.setPort(config.smtpPort());
            sender.setUsername(config.smtpUser());
            sender.setPassword(config.smtpPasswordPlain());
            Properties props = sender.getJavaMailProperties();
            props.put("mail.transport.protocol", "smtp");
            props.put("mail.smtp.auth", config.smtpUser() != null);
            props.put("mail.smtp.starttls.enable", config.smtpTls());
            props.put("mail.smtp.connectiontimeout", "10000");
            props.put("mail.smtp.timeout", "10000");
            props.put("mail.smtp.writetimeout", "10000");
            return sender;
        }
    }

}
