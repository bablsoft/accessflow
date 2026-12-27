package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;

/**
 * Builds the JSON body for Telegram Bot API {@code sendMessage} calls. Uses MarkdownV2 so the
 * SQL preview renders inside a code block; reserved characters in dynamic values are escaped
 * per the
 * <a href="https://core.telegram.org/bots/api#formatting-options">MarkdownV2 spec</a>.
 */
@Component
@RequiredArgsConstructor
class TelegramMessageFactory {

    private static final int TELEGRAM_MESSAGE_LIMIT = 4096;

    private final ObjectMapper objectMapper;

    String buildEventBody(NotificationContext ctx, String chatId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("chat_id", chatId);
        body.put("parse_mode", "MarkdownV2");
        body.put("disable_web_page_preview", true);
        body.put("text", truncate(buildEventText(ctx)));
        return objectMapper.writeValueAsString(body);
    }

    String buildTestBody(String chatId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("chat_id", chatId);
        body.put("parse_mode", "MarkdownV2");
        body.put("text", escape("AccessFlow notification channel test successful"));
        return objectMapper.writeValueAsString(body);
    }

    private static String buildEventText(NotificationContext ctx) {
        var sb = new StringBuilder();
        sb.append("*").append(escape(headerLabel(ctx))).append("*\n\n");
        if (ctx.digest() != null) {
            var d = ctx.digest();
            appendField(sb, "Week", d.weekStart() + " - " + d.weekEnd());
            appendField(sb, "Queries this week", Long.toString(d.totalQueries()));
            appendField(sb, "Pending approvals", Long.toString(d.pendingApprovals()));
            appendField(sb, "Open anomalies", Long.toString(d.openAnomalies()));
            appendField(sb, "Open suggestions", Long.toString(d.openSuggestions()));
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("Open your dashboard")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        if (ctx.attestationCampaignId() != null) {
            appendField(sb, "Campaign", nullToDash(ctx.attestationCampaignName()));
            if (ctx.attestationDueAt() != null) {
                appendField(sb, "Due", ctx.attestationDueAt().toString());
            }
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("Open recertification queue")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        // #942: data budgets — shared field set with the other chat channels.
        if (ctx.isDataBudgetEvent()) {
            for (var field : DataBudgetText.fields(ctx)) {
                appendField(sb, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("Open the query editor")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        // #895: connector-scoped API-governance events — shared field set with the other chat channels.
        if (ctx.isApiConnectorEvent()) {
            for (var field : ApiConnectorText.fields(ctx)) {
                appendField(sb, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("Open connector settings")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        // #882: schema-change promotions and drift carry the pipeline in datasourceName too.
        if (ctx.isSchemaChangeEvent()) {
            if (ctx.schemaChangeSetName() != null) {
                appendField(sb, "Change set", ctx.schemaChangeSetName());
            }
            appendField(sb, "Pipeline", nullToDash(ctx.datasourceName()));
            appendField(sb, "Environment", nullToDash(ctx.environmentName()));
            if (ctx.submitterEmail() != null) {
                appendField(sb, "Promoted by", ctx.submitterEmail());
            }
            if (ctx.eventType() == NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED
                    && ctx.schemaChangeStatus() != null) {
                appendField(sb, "Status", ctx.schemaChangeStatus());
            }
            if (ctx.schemaChangeErrorMessage() != null) {
                appendField(sb, "Error", SchemaChangeText.truncate(ctx.schemaChangeErrorMessage()));
            }
            if (ctx.driftNewFindingCount() != null) {
                appendField(sb, "New findings", String.valueOf(ctx.driftNewFindingCount()));
            }
            return sb.toString();
        }
        // #695: deployment governance — the pipeline name rides in datasourceName.
        if (ctx.deploymentRequestId() != null) {
            appendField(sb, "Pipeline", nullToDash(ctx.datasourceName()));
            appendField(sb, "Environment", nullToDash(ctx.environmentName()));
            appendField(sb, "Version", nullToDash(ctx.deploymentVersion()));
            appendField(sb, "Submitted by", nullToDash(ctx.submitterEmail()));
            if (ctx.riskLevel() != null) {
                appendField(sb, "Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore()));
            }
            if (ctx.deploymentOutcome() != null) {
                appendField(sb, "Outcome", ctx.deploymentOutcome().name());
            }
            if (DeploymentVerificationText.applies(ctx)) {
                appendField(sb, "Verification", DeploymentVerificationText.detail(ctx));
                appendField(sb, "Next step", DeploymentVerificationText.RECOMMENDATION);
            }
            return sb.toString();
        }
        // AF-383: behavioural anomalies — shared field set with the other chat channels. The
        // flagged user submitted nothing, so the generic "Submitted by" would mislabel them.
        if (AnomalyText.applies(ctx)) {
            for (var field : AnomalyText.fields(ctx)) {
                appendField(sb, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("View in AccessFlow")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        // #625: unused grants — shared field set with the other chat channels. Nobody submitted
        // anything, and the resource may be an API connector, so the generic lines would mislabel
        // both.
        if (GrantStaleText.applies(ctx)) {
            for (var field : GrantStaleText.fields(ctx)) {
                appendField(sb, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                sb.append("\n[").append(escape("View in AccessFlow")).append("](")
                        .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
            }
            return sb.toString();
        }
        appendField(sb, "Datasource", nullToDash(ctx.datasourceName()));
        appendField(sb, SubmitterLabel.of(ctx), nullToDash(ctx.submitterEmail()));
        if (ctx.queryType() != null) {
            appendField(sb, "Query Type", ctx.queryType().name());
        }
        if (ctx.riskLevel() != null) {
            appendField(sb, "Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore()));
        }
        if (ctx.reviewerDisplayName() != null) {
            appendField(sb, "Reviewer", ctx.reviewerDisplayName());
        }
        if (ctx.eventType() == NotificationEventType.REVIEW_TIMEOUT
                && ctx.approvalTimeoutHours() != null) {
            appendField(sb, "Auto-rejected after", ctx.approvalTimeoutHours() + " hours");
        }
        // #626: sensitive result export — classification list, format/row-count summary, and how
        // the result left when it was mailed rather than downloaded.
        if (ctx.exportClassifications() != null && !ctx.exportClassifications().isBlank()) {
            appendField(sb, "Classifications", ctx.exportClassifications());
        }
        if (ctx.exportFormat() != null) {
            appendField(sb, "Export", ctx.executionRowsAffected() != null
                    ? ctx.exportFormat() + " - " + ctx.executionRowsAffected() + " rows"
                    : ctx.exportFormat());
        }
        if (ExportDeliveryText.applies(ctx)) {
            appendField(sb, ExportDeliveryText.LABEL, ExportDeliveryText.EMAIL_ATTACHMENT);
        }
        if (ctx.fullSqlText() != null && !ctx.fullSqlText().isBlank()) {
            var preview = ctx.sqlPreview300() != null ? ctx.sqlPreview300() : "";
            sb.append("\n*").append(escape("SQL Preview")).append("*\n");
            sb.append("```sql\n").append(escapeForCodeBlock(ChatValue.code(preview)))
                    .append("\n```\n");
        }
        if (ctx.reviewUrl() != null) {
            sb.append("\n[").append(escape("View in AccessFlow")).append("](")
                    .append(escapeUrl(ctx.reviewUrl().toString())).append(")");
        }
        return sb.toString();
    }

    /** The value on one line: with a line break in it, what follows would read as a field of its own. */
    private static void appendField(StringBuilder sb, String label, String value) {
        sb.append("*").append(escape(label)).append(":* ")
                .append(escape(ChatValue.singleLine(value))).append("\n");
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

    private static String truncate(String text) {
        return text.length() > TELEGRAM_MESSAGE_LIMIT
                ? text.substring(0, TELEGRAM_MESSAGE_LIMIT)
                : text;
    }

    private static String escape(String input) {
        if (input == null) {
            return "";
        }
        var sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if ("_*[]()~`>#+-=|{}.!\\".indexOf(c) >= 0) {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String escapeForCodeBlock(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("`", "\\`");
    }

    private static String escapeUrl(String url) {
        if (url == null) {
            return "";
        }
        return url.replace("\\", "\\\\").replace(")", "\\)");
    }
}
