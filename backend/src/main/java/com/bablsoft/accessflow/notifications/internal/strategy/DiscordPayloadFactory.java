package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.codec.DiscordChannelConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds Discord webhook payloads (rich embeds) per the
 * <a href="https://discord.com/developers/docs/resources/webhook#execute-webhook">execute-webhook</a>
 * contract. The payload mirrors the Slack Block Kit layout (header, summary fields, SQL preview,
 * review URL) so operators see the same information across channels.
 */
@Component
@RequiredArgsConstructor
class DiscordPayloadFactory {

    private static final int DISCORD_EMBED_DESCRIPTION_LIMIT = 4096;

    private final ObjectMapper objectMapper;

    String buildEventBody(NotificationContext ctx, DiscordChannelConfig config) {
        var envelope = new LinkedHashMap<String, Object>();
        applyIdentityOverrides(envelope, config);
        envelope.put("content", headerLabel(ctx));
        envelope.put("embeds", List.of(buildEventEmbed(ctx)));
        // An incoming webhook parses every mention by default; an alert never means to ping.
        envelope.put("allowed_mentions", Map.of("parse", List.of()));
        return objectMapper.writeValueAsString(envelope);
    }

    String buildTestBody(DiscordChannelConfig config) {
        var envelope = new LinkedHashMap<String, Object>();
        applyIdentityOverrides(envelope, config);
        envelope.put("content", "AccessFlow notification channel test successful");
        return objectMapper.writeValueAsString(envelope);
    }

    private static void applyIdentityOverrides(Map<String, Object> envelope,
                                               DiscordChannelConfig config) {
        if (config.username() != null && !config.username().isBlank()) {
            envelope.put("username", config.username());
        }
        if (config.avatarUrl() != null && !config.avatarUrl().isBlank()) {
            envelope.put("avatar_url", config.avatarUrl());
        }
    }

    private static Map<String, Object> buildEventEmbed(NotificationContext ctx) {
        var embed = new LinkedHashMap<String, Object>();
        embed.put("title", headerLabel(ctx));
        embed.put("color", embedColor(ctx.riskLevel()));
        if (ctx.fullSqlText() != null && !ctx.fullSqlText().isBlank()) {
            embed.put("description", buildDescription(ctx));
        }
        var fields = new ArrayList<Map<String, Object>>();
        if (ctx.digest() != null) {
            var d = ctx.digest();
            addField(fields, "Week", d.weekStart() + " – " + d.weekEnd());
            addField(fields, "Queries this week", Long.toString(d.totalQueries()));
            addField(fields, "Pending approvals", Long.toString(d.pendingApprovals()));
            addField(fields, "Open anomalies", Long.toString(d.openAnomalies()));
            addField(fields, "Open suggestions", Long.toString(d.openSuggestions()));
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Dashboard", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        if (ctx.attestationCampaignId() != null) {
            addField(fields, "Campaign", nullToDash(ctx.attestationCampaignName()));
            if (ctx.attestationDueAt() != null) {
                addField(fields, "Due", ctx.attestationDueAt().toString());
            }
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Review URL", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        // #942: data budgets — shared field set with the other chat channels.
        if (ctx.isDataBudgetEvent()) {
            for (var field : DataBudgetText.fields(ctx)) {
                addField(fields, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Open", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        // #895: connector-scoped API-governance events — shared field set with the other chat channels.
        if (ctx.isApiConnectorEvent()) {
            for (var field : ApiConnectorText.fields(ctx)) {
                addField(fields, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Open", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        // #882: schema-change promotions and drift carry the pipeline in datasourceName too.
        if (ctx.isSchemaChangeEvent()) {
            if (ctx.schemaChangeSetName() != null) {
                addField(fields, "Change set", ctx.schemaChangeSetName());
            }
            addField(fields, "Pipeline", nullToDash(ctx.datasourceName()));
            addField(fields, "Environment", nullToDash(ctx.environmentName()));
            if (ctx.submitterEmail() != null) {
                addField(fields, "Promoted by", ctx.submitterEmail());
            }
            if (ctx.eventType() == NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED
                    && ctx.schemaChangeStatus() != null) {
                addField(fields, "Status", ctx.schemaChangeStatus());
            }
            if (ctx.schemaChangeErrorMessage() != null) {
                addField(fields, "Error", SchemaChangeText.truncate(ctx.schemaChangeErrorMessage()));
            }
            if (ctx.driftNewFindingCount() != null) {
                addField(fields, "New findings", String.valueOf(ctx.driftNewFindingCount()));
            }
            embed.put("fields", fields);
            return embed;
        }
        // #695: deployment governance — the pipeline name rides in datasourceName.
        if (ctx.deploymentRequestId() != null) {
            addField(fields, "Pipeline", nullToDash(ctx.datasourceName()));
            addField(fields, "Environment", nullToDash(ctx.environmentName()));
            addField(fields, "Version", nullToDash(ctx.deploymentVersion()));
            addField(fields, "Submitted by", nullToDash(ctx.submitterEmail()));
            if (ctx.riskLevel() != null) {
                addField(fields, "Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore()));
            }
            if (ctx.deploymentOutcome() != null) {
                addField(fields, "Outcome", ctx.deploymentOutcome().name());
            }
            if (DeploymentVerificationText.applies(ctx)) {
                addField(fields, "Verification", DeploymentVerificationText.detail(ctx));
                addField(fields, "Next step", DeploymentVerificationText.RECOMMENDATION);
            }
            embed.put("fields", fields);
            return embed;
        }
        // AF-383: behavioural anomalies — shared field set with the other chat channels. The
        // flagged user submitted nothing, so the generic "Submitted by" would mislabel them.
        if (AnomalyText.applies(ctx)) {
            for (var field : AnomalyText.fields(ctx)) {
                addField(fields, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Review URL", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        // #625: unused grants — shared field set with the other chat channels. Nobody submitted
        // anything, and the resource may be an API connector, so the generic lines would mislabel
        // both.
        if (GrantStaleText.applies(ctx)) {
            for (var field : GrantStaleText.fields(ctx)) {
                addField(fields, field.getKey(), field.getValue());
            }
            if (ctx.reviewUrl() != null) {
                addLinkField(fields, "Review URL", ctx.reviewUrl().toString());
                embed.put("url", ctx.reviewUrl().toString());
            }
            embed.put("fields", fields);
            return embed;
        }
        addField(fields, "Datasource", nullToDash(ctx.datasourceName()));
        addField(fields, SubmitterLabel.of(ctx), nullToDash(ctx.submitterEmail()));
        if (ctx.queryType() != null) {
            addField(fields, "Query Type", ctx.queryType().name());
        }
        if (ctx.riskLevel() != null) {
            addField(fields, "Risk Level", riskBadge(ctx.riskLevel(), ctx.riskScore()));
        }
        if (ctx.reviewerDisplayName() != null) {
            addField(fields, "Reviewer", ctx.reviewerDisplayName());
        }
        if (ctx.eventType() == NotificationEventType.REVIEW_TIMEOUT
                && ctx.approvalTimeoutHours() != null) {
            addField(fields, "Auto-rejected after", ctx.approvalTimeoutHours() + " hours");
        }
        // #626: sensitive result export — classification list, format/row-count summary, and how
        // the result left when it was mailed rather than downloaded.
        if (ctx.exportClassifications() != null && !ctx.exportClassifications().isBlank()) {
            addField(fields, "Classifications", ctx.exportClassifications());
        }
        if (ctx.exportFormat() != null) {
            addField(fields, "Export", ctx.executionRowsAffected() != null
                    ? ctx.exportFormat() + " · " + ctx.executionRowsAffected() + " rows"
                    : ctx.exportFormat());
        }
        if (ExportDeliveryText.applies(ctx)) {
            addField(fields, ExportDeliveryText.LABEL, ExportDeliveryText.EMAIL_ATTACHMENT);
        }
        if (ctx.reviewUrl() != null) {
            addLinkField(fields, "Review URL", ctx.reviewUrl().toString());
            embed.put("url", ctx.reviewUrl().toString());
        }
        embed.put("fields", fields);
        return embed;
    }

    private static String buildDescription(NotificationContext ctx) {
        var sql = ChatValue.fenceSafe(ChatValue.code(ctx.sqlPreview300()));
        var fenced = "```sql\n" + sql + "\n```";
        if (fenced.length() > DISCORD_EMBED_DESCRIPTION_LIMIT) {
            return fenced.substring(0, DISCORD_EMBED_DESCRIPTION_LIMIT);
        }
        return fenced;
    }

    /** A value: one line, with the Markdown and the mention syntax of an embed escaped. */
    private static void addField(List<Map<String, Object>> fields, String name, String value) {
        add(fields, name, ChatMarkdown.discord(ChatValue.singleLine(value),
                ChatMarkdown.DISCORD_FIELD_LIMIT));
    }

    /** A link the builder wrote itself, sent as is so Discord still makes it clickable. */
    private static void addLinkField(List<Map<String, Object>> fields, String name, String url) {
        add(fields, name, url);
    }

    private static void add(List<Map<String, Object>> fields, String name, String text) {
        var field = new LinkedHashMap<String, Object>();
        field.put("name", name);
        field.put("value", text);
        field.put("inline", true);
        fields.add(field);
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

    private static int embedColor(RiskLevel level) {
        if (level == null) {
            return 0x2563eb;
        }
        return switch (level) {
            case LOW -> 0x16a34a;
            case MEDIUM -> 0xeab308;
            case HIGH -> 0xea580c;
            case CRITICAL -> 0xdc2626;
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
}
