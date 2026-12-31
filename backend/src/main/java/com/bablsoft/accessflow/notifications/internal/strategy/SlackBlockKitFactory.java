package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.HeaderBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.composition.TextObject;
import com.slack.api.model.block.element.ButtonElement;
import com.slack.api.webhook.Payload;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Builds {@link Payload} objects (Slack incoming-webhook envelope) for each event type per
 * {@code docs/08-notifications.md} §Slack. Payloads are constructed using the typed Block Kit
 * builders from the official Slack Java SDK so the wire shape is validated by the SDK rather
 * than hand-rolled.
 */
@Component
class SlackBlockKitFactory {

    // Payload.channel is @Deprecated in the Slack SDK with no replacement: app-managed webhooks
    // ignore it, but legacy custom integrations still honour it, and AccessFlow exposes the
    // override as a configurable channel setting. Dropping it would silently remove that feature,
    // so the call stays until the custom-integration path itself is retired.
    @SuppressWarnings("deprecation")
    Payload buildEventPayload(NotificationContext ctx, String optionalChannelOverride) {
        return Payload.builder()
                .channel(blankToNull(optionalChannelOverride))
                .text(headerLabel(ctx))
                .blocks(buildBlocks(ctx, false))
                .build();
    }

    /**
     * Block list for the bot-token ({@code chat.postMessage}) delivery path. When
     * {@code withActionButtons} is set (review-request messages with a configured Slack app), an
     * Approve / Reject action block is appended carrying the query request id as the button value.
     */
    List<LayoutBlock> buildBlocks(NotificationContext ctx, boolean withActionButtons) {
        var blocks = new ArrayList<LayoutBlock>();
        blocks.add(headerBlock(headerLabel(ctx)));
        blocks.add(summarySection(ctx));
        if (ctx.fullSqlText() != null && !ctx.fullSqlText().isBlank()) {
            blocks.add(sqlPreviewSection(ctx.sqlPreview300()));
        }
        if (withActionButtons && ctx.queryRequestId() != null) {
            blocks.add(reviewActionsBlock(ctx));
        } else if (ctx.reviewUrl() != null) {
            blocks.add(actionsBlock(ctx.reviewUrl().toString()));
        }
        return blocks;
    }

    String fallbackText(NotificationContext ctx) {
        return headerLabel(ctx);
    }

    @SuppressWarnings("deprecation") // see buildEventPayload
    Payload buildTestPayload(String optionalChannelOverride) {
        var blocks = List.<LayoutBlock>of(textSection(TEST_TEXT));
        return Payload.builder()
                .channel(blankToNull(optionalChannelOverride))
                .text(TEST_TEXT)
                .blocks(blocks)
                .build();
    }

    String testText() {
        return TEST_TEXT;
    }

    private static final String TEST_TEXT = "AccessFlow notification channel test successful";

    private static HeaderBlock headerBlock(String label) {
        return HeaderBlock.builder()
                .text(PlainTextObject.builder().text(label).build())
                .build();
    }

    private static SectionBlock summarySection(NotificationContext ctx) {
        if (ctx.digest() != null) {
            return digestSection(ctx.digest());
        }
        if (ctx.attestationCampaignId() != null) {
            return attestationSection(ctx);
        }
        if (ctx.deploymentRequestId() != null) {
            return deploymentSection(ctx);
        }
        if (ctx.apiRequestId() != null) {
            return apiRequestSection(ctx);
        }
        if (ctx.isSchemaChangeEvent()) {
            return schemaChangeSection(ctx);
        }
        if (ctx.isDataBudgetEvent()) {
            return dataBudgetSection(ctx);
        }
        if (ctx.isApiConnectorEvent()) {
            return apiConnectorSection(ctx);
        }
        if (AnomalyText.applies(ctx)) {
            return anomalySection(ctx);
        }
        if (GrantStaleText.applies(ctx)) {
            return grantStaleSection(ctx);
        }
        var fields = new ArrayList<TextObject>();
        fields.add(field("Datasource", nullToDash(ctx.datasourceName())));
        // The one recipient of an approved erasure is its submitter, and the context names nobody.
        if (ctx.eventType() != NotificationEventType.ERASURE_APPROVED) {
            fields.add(field(SubmitterLabel.of(ctx), nullToDash(ctx.submitterEmail())));
        }
        if (ctx.queryType() != null) {
            fields.add(field("Query Type", ctx.queryType()));
        }
        if (ctx.riskLevel() != null) {
            fields.add(field("Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore())));
        }
        if (ctx.reviewerDisplayName() != null) {
            fields.add(field("Reviewer", ctx.reviewerDisplayName()));
        }
        if (ctx.eventType() == NotificationEventType.REVIEW_TIMEOUT
                && ctx.approvalTimeoutHours() != null) {
            fields.add(field("Auto-rejected after", ctx.approvalTimeoutHours() + " hours"));
        }
        // #626: sensitive result export — classification list, format/row-count summary, and how
        // the result left when it was mailed rather than downloaded.
        if (ctx.exportClassifications() != null && !ctx.exportClassifications().isBlank()) {
            fields.add(field("Classifications", ctx.exportClassifications()));
        }
        if (ctx.exportFormat() != null) {
            var export = ctx.executionRowsAffected() != null
                    ? ctx.exportFormat() + " · " + ctx.executionRowsAffected() + " rows"
                    : ctx.exportFormat();
            fields.add(field("Export", export));
        }
        if (ExportDeliveryText.applies(ctx)) {
            fields.add(field(ExportDeliveryText.LABEL, ExportDeliveryText.EMAIL_ATTACHMENT));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // #695: deployment governance — "Datasource" would mislabel the pipeline, so the
    // DEPLOYMENT_* events render their own field set instead of the generic query fields.
    private static SectionBlock deploymentSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        fields.add(field("Pipeline", nullToDash(ctx.datasourceName())));
        fields.add(field("Environment", nullToDash(ctx.environmentName())));
        fields.add(field("Version", nullToDash(ctx.deploymentVersion())));
        fields.add(field("Submitted by", nullToDash(ctx.submitterEmail())));
        if (ctx.riskLevel() != null) {
            fields.add(field("Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore())));
        }
        if (ctx.deploymentOutcome() != null) {
            fields.add(field("Outcome", ctx.deploymentOutcome().name()));
        }
        if (DeploymentVerificationText.applies(ctx)) {
            fields.add(field("Verification", DeploymentVerificationText.detail(ctx)));
            fields.add(field("Next step", DeploymentVerificationText.RECOMMENDATION));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // #1486: an API request reaches Slack only as a direct message. The connector rides in
    // datasourceName and the verb and path in justification.
    private static SectionBlock apiRequestSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        fields.add(field("API connector", ctx.datasourceName()));
        fields.add(field("API call", withoutQueryString(ctx.justification())));
        fields.add(field("Submitted by", ctx.submitterEmail()));
        if (ctx.riskLevel() != null) {
            fields.add(field("Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore())));
        }
        if (ctx.emergencyAccess()) {
            fields.add(field("Access", "Break-glass"));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    /** A query string can carry a key or a token, which does not belong in Slack. */
    private static String withoutQueryString(String apiCall) {
        return apiCall == null ? null : apiCall.split("\\?", 2)[0];
    }

    // #882: schema-change promotions and drift carry the pipeline in datasourceName too.
    private static SectionBlock schemaChangeSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        if (ctx.schemaChangeSetName() != null) {
            fields.add(field("Change set", ctx.schemaChangeSetName()));
        }
        fields.add(field("Pipeline", nullToDash(ctx.datasourceName())));
        fields.add(field("Environment", nullToDash(ctx.environmentName())));
        if (ctx.submitterEmail() != null) {
            fields.add(field("Promoted by", ctx.submitterEmail()));
        }
        if (ctx.eventType() == NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED
                && ctx.schemaChangeStatus() != null) {
            fields.add(field("Status", ctx.schemaChangeStatus()));
        }
        if (ctx.schemaChangeErrorMessage() != null) {
            fields.add(field("Error", SchemaChangeText.truncate(ctx.schemaChangeErrorMessage())));
        }
        if (ctx.driftNewFindingCount() != null) {
            fields.add(field("New findings", ctx.driftNewFindingCount()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // #895: connector-scoped API-governance events — shared field set with the other chat channels.
    private static SectionBlock apiConnectorSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        for (var entry : ApiConnectorText.fields(ctx)) {
            fields.add(field(entry.getKey(), entry.getValue()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // #942: data budgets — shared field set with the other chat channels.
    private static SectionBlock dataBudgetSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        for (var entry : DataBudgetText.fields(ctx)) {
            fields.add(field(entry.getKey(), entry.getValue()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // AF-383: behavioural anomalies — shared field set with the other chat channels. The flagged
    // user submitted nothing, so the generic "Submitted by" would mislabel them.
    private static SectionBlock anomalySection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        for (var entry : AnomalyText.fields(ctx)) {
            fields.add(field(entry.getKey(), entry.getValue()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    // #625: unused grants — shared field set with the other chat channels. Nobody submitted
    // anything, and the resource may be an API connector, so the generic lines would mislabel both.
    private static SectionBlock grantStaleSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        for (var entry : GrantStaleText.fields(ctx)) {
            fields.add(field(entry.getKey(), entry.getValue()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    private static SectionBlock attestationSection(NotificationContext ctx) {
        var fields = new ArrayList<TextObject>();
        fields.add(field("Campaign", nullToDash(ctx.attestationCampaignName())));
        if (ctx.attestationDueAt() != null) {
            fields.add(field("Due", ctx.attestationDueAt()));
        }
        return SectionBlock.builder().fields(fields).build();
    }

    private static SectionBlock digestSection(com.bablsoft.accessflow.notifications.internal.WeeklyDigestData d) {
        var fields = new ArrayList<TextObject>();
        fields.add(field("Week", d.weekStart() + " – " + d.weekEnd()));
        fields.add(field("Queries this week", d.totalQueries()));
        fields.add(field("Pending approvals", d.pendingApprovals()));
        fields.add(field("Open anomalies", d.openAnomalies()));
        fields.add(field("Open suggestions", d.openSuggestions()));
        return SectionBlock.builder().fields(fields).build();
    }

    /**
     * The SQL stays inside its code block whatever it holds: there it cannot be read as mrkdwn, and
     * a line of it cannot pass for a field of the message.
     */
    private static SectionBlock sqlPreviewSection(String preview) {
        var label = "*SQL Preview:*\n";
        // The two fences and a space on either side of the SQL.
        var room = SlackMrkdwn.TEXT_LIMIT - label.length() - 8;
        var sql = SlackMrkdwn.escape(ChatValue.fenceSafe(ChatValue.code(preview)), room);
        return SectionBlock.builder().text(mrkdwn(label + SlackMrkdwn.fence(sql))).build();
    }

    private static ActionsBlock actionsBlock(String url) {
        var button = ButtonElement.builder()
                .text(PlainTextObject.builder().text("View in AccessFlow").build())
                .url(url)
                .style("primary")
                .build();
        return ActionsBlock.builder().elements(List.of(button)).build();
    }

    private static ActionsBlock reviewActionsBlock(NotificationContext ctx) {
        var queryRequestId = ctx.queryRequestId().toString();
        var elements = new ArrayList<com.slack.api.model.block.element.BlockElement>();
        elements.add(ButtonElement.builder()
                .text(PlainTextObject.builder().text("Approve").build())
                .style("primary")
                .actionId("approve")
                .value(queryRequestId)
                .build());
        elements.add(ButtonElement.builder()
                .text(PlainTextObject.builder().text("Reject").build())
                .style("danger")
                .actionId("reject")
                .value(queryRequestId)
                .build());
        if (ctx.reviewUrl() != null) {
            elements.add(ButtonElement.builder()
                    .text(PlainTextObject.builder().text("View in AccessFlow").build())
                    .url(ctx.reviewUrl().toString())
                    .build());
        }
        return ActionsBlock.builder().elements(elements).build();
    }

    private static SectionBlock textSection(String text) {
        return SectionBlock.builder().text(mrkdwn(text)).build();
    }

    /**
     * One summary field. The label is the builder's own markup; the value is not, and is shown on
     * one line with Slack's control characters escaped. Slack has no escape for its styling
     * characters, so a value that holds one is sent as {@code plain_text}, which shows it as typed.
     */
    private static TextObject field(String label, Object value) {
        var text = ChatValue.singleLine(Objects.toString(value, null));
        if (SlackMrkdwn.styles(text)) {
            var plainLabel = label + ":\n";
            return plain(plainLabel
                    + SlackMrkdwn.escape(text, SlackMrkdwn.FIELD_LIMIT - plainLabel.length()));
        }
        var boldLabel = "*" + label + ":*\n";
        return mrkdwn(boldLabel + SlackMrkdwn.escape(text, SlackMrkdwn.FIELD_LIMIT - boldLabel.length()));
    }

    /** {@code verbatim}: Slack links no bare URL or #channel and reads no @here in the text. */
    private static MarkdownTextObject mrkdwn(String text) {
        return MarkdownTextObject.builder().text(text).verbatim(true).build();
    }

    private static PlainTextObject plain(String text) {
        return PlainTextObject.builder().text(text).emoji(false).build();
    }

    private static String headerLabel(NotificationContext ctx) {
        return switch (ctx.eventType()) {
            case QUERY_SUBMITTED -> "🔍 New Query Awaiting Review";
            case QUERY_APPROVED -> "✅ Query Approved";
            case QUERY_REJECTED -> "❌ Query Rejected";
            case QUERY_ESCALATED -> "⚠️ Query Escalated for Review";
            case REVIEW_ESCALATED -> "⏫ Review Escalated (no decision yet)";
            case REVIEW_NUDGE -> "🔔 Reminder: Request Awaiting Your Review";
            case REVIEW_STAGE_ADVANCED -> "➡️ Your Turn: Query Awaiting Your Review";
            // #627: recurring occurrence result delivery to the submitter.
            case QUERY_EXECUTED -> ctx.executionStatus() == QueryStatus.FAILED
                    ? "❌ Recurring Query Run Failed"
                    : "🔁 Recurring Query Results Ready";
            case REVIEW_TIMEOUT -> "⌛ Query Auto-Rejected (review timeout)";
            case AI_HIGH_RISK -> "🚨 AI Flagged High-Risk Query";
            case TEST -> "AccessFlow Test";
            case ANOMALY_DETECTED -> "🚨 Behavioral Anomaly Detected";
            case GRANT_STALE -> "🧹 Unused Access Grant";
            case SENSITIVE_RESULT_EXPORTED -> "📤 Sensitive Data Exported";
            case BREAK_GLASS_EXECUTED -> "🚨 Break-glass Query Executed";
            case WEEKLY_DIGEST -> "📊 Weekly Digest";
            case ATTESTATION_CAMPAIGN_OPENED -> "📋 Access Recertification Campaign Opened";
            case ERASURE_APPROVED -> "🗑️ Data Erasure Approved";
            case ACCESS_REQUEST_SUBMITTED, ACCESS_REQUEST_APPROVED, ACCESS_REQUEST_REJECTED,
                 ACCESS_GRANT_EXPIRED, ACCESS_GRANT_REVOKED -> "🔐 Access Request";
            case API_REQUEST_SUBMITTED -> "🔌 New API Call Awaiting Review";
            case API_REQUEST_APPROVED -> "✅ API Call Approved";
            case API_REQUEST_EXECUTED -> "🚀 API Call Executed";
            case API_REQUEST_FAILED -> "❌ API Call Failed";
            case API_CONNECTOR_OAUTH2_TOKEN_FAILED -> "🔑 API Connector Token Failure";
            case API_CONNECTOR_DRIFT -> "🧬 API Connector Schema Drift";
            case API_CONNECTOR_UNHEALTHY -> "🚨 API Connector Unhealthy";
            case API_CONNECTOR_BUDGET_EXCEEDED -> "💸 API Connector Budget Reached";
            case API_CONNECTOR_SECRET_STALE -> "⏳ API Connector Secret Stale";
            // #695: deployment governance
            case DEPLOYMENT_SUBMITTED -> "🚀 New Deployment Awaiting Review";
            case DEPLOYMENT_APPROVED -> "✅ Deployment Approved";
            case DEPLOYMENT_REJECTED -> "❌ Deployment Rejected";
            case DEPLOYMENT_OUTCOME_FAILED -> "🚨 Deployment Failed or Rolled Back";
            case DEPLOYMENT_BREAK_GLASS_EXECUTED -> "🚨 Break-glass Deployment Executed";
            case DEPLOYMENT_VERIFICATION_FAILED -> DeploymentVerificationText.TITLE;
            case SCHEMA_CHANGE_PROMOTION_SUBMITTED -> "🧱 Schema Change Awaiting Review";
            case SCHEMA_CHANGE_PROMOTION_APPLIED -> "✅ Schema Change Applied";
            case SCHEMA_CHANGE_PROMOTION_FAILED -> "🚨 Schema Change Failed";
            case SCHEMA_DRIFT_DETECTED -> "⚠️ Schema Drift Detected";
            case DATA_BUDGET_THRESHOLD_REACHED -> "📊 Data Budget Warning Threshold Reached";
            case DATA_BUDGET_EXHAUSTED -> "🛑 Data Budget Exhausted";
        };
    }

    private static String riskBadge(RiskLevel level, Integer score) {
        var emoji = switch (level) {
            case LOW -> "🟢";
            case MEDIUM -> "🟡";
            case HIGH -> "🟠";
            case CRITICAL -> "🔴";
        };
        return score != null
                ? emoji + " " + level + " (score: " + score + ")"
                : emoji + " " + level;
    }

    private static String nullToDash(String value) {
        return (value == null || value.isBlank()) ? "—" : value;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
