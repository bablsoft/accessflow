package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.internal.NotificationContext;

/**
 * Shared plain-text summary / description rendering for the ticketing channels (AF-453). Both
 * ServiceNow ({@code short_description} / {@code description}) and Jira ({@code summary} /
 * {@code description}, REST v2 plain text) consume the same shape. A deployment context (#991)
 * renders the change-ticket shape: pipeline, environment, version, run provenance and freeze status.
 */
final class TicketDescriptionBuilder {

    private static final int SUMMARY_MAX_LENGTH = 255;

    private TicketDescriptionBuilder() {
    }

    static String summary(NotificationContext ctx) {
        var hasDatasource = ctx.datasourceName() != null && !ctx.datasourceName().isBlank();
        var datasource = hasDatasource ? ctx.datasourceName() : "a datasource";
        var headline = switch (ctx.eventType()) {
            case DEPLOYMENT_SUBMITTED -> deploymentHeadline(ctx, "awaiting approval");
            case DEPLOYMENT_APPROVED -> deploymentHeadline(ctx, "approved");
            case QUERY_REJECTED -> "Query rejected on " + datasource;
            case QUERY_ESCALATED -> "Query escalated for review on " + datasource;
            case REVIEW_ESCALATED -> "Review escalated — no decision yet on " + datasource;
            case REVIEW_NUDGE -> "Reminder: request awaiting review on " + datasource;
            // #1365: no TicketingTrigger maps it — spelled out so one added later reads properly.
            case REVIEW_STAGE_ADVANCED -> "Query awaiting next-stage review on " + datasource;
            case REVIEW_TIMEOUT -> "Query review timed out on " + datasource;
            // #882: no TicketingTrigger maps these, so they never open a ticket today — spelled out
            // so one added later renders a real headline rather than the enum name.
            case SCHEMA_CHANGE_PROMOTION_SUBMITTED ->
                    "Schema change awaiting review on pipeline " + datasource;
            case SCHEMA_CHANGE_PROMOTION_APPLIED -> "Schema change applied on pipeline " + datasource;
            case SCHEMA_CHANGE_PROMOTION_FAILED -> "Schema change failed on pipeline " + datasource;
            case SCHEMA_DRIFT_DETECTED -> "Schema drift detected on pipeline " + datasource;
            // #942: no TicketingTrigger maps these either — spelled out for the same reason.
            case DATA_BUDGET_THRESHOLD_REACHED ->
                    "Data budget warning threshold reached on " + datasource;
            case DATA_BUDGET_EXHAUSTED -> "Data budget exhausted on " + datasource;
            default -> hasDatasource
                    ? ctx.eventType().name() + " on " + datasource
                    : ctx.eventType().name();
        };
        var summary = "[AccessFlow] " + headline;
        return summary.length() > SUMMARY_MAX_LENGTH
                ? summary.substring(0, SUMMARY_MAX_LENGTH)
                : summary;
    }

    private static String deploymentHeadline(NotificationContext ctx, String state) {
        return "Deployment " + orUnknown(ctx.deploymentVersion()) + " to "
                + orUnknown(ctx.environmentName()) + " " + state + " ("
                + orUnknown(ctx.datasourceName()) + ")";
    }

    private static String orUnknown(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }

    static String description(NotificationContext ctx) {
        if (ctx.queryRequestId() == null && ctx.deploymentRequestId() != null) {
            return deploymentDescription(ctx);
        }
        var sb = new StringBuilder();
        sb.append("Event: ").append(ctx.eventType().name()).append('\n');
        if (ctx.queryRequestId() != null) {
            sb.append("Query request: ").append(ctx.queryRequestId()).append('\n');
        }
        if (ctx.datasourceName() != null) {
            sb.append("Datasource: ").append(ctx.datasourceName()).append('\n');
        }
        appendSubmitterAndRisk(sb, ctx);
        appendLine(sb, "Justification", ctx.justification());
        if (ctx.reviewerComment() != null && !ctx.reviewerComment().isBlank()) {
            sb.append("Reviewer comment: ").append(ctx.reviewerComment()).append('\n');
        }
        if (ctx.sqlPreview300() != null) {
            sb.append('\n').append("Query preview:\n").append(ctx.sqlPreview300()).append('\n');
        }
        if (ctx.reviewUrl() != null) {
            sb.append('\n').append("Review in AccessFlow: ").append(ctx.reviewUrl());
        }
        return sb.toString();
    }

    private static String deploymentDescription(NotificationContext ctx) {
        var details = ctx.deployment();
        var sb = new StringBuilder();
        sb.append("Event: ").append(ctx.eventType().name()).append('\n');
        sb.append("Deployment request: ").append(ctx.deploymentRequestId()).append('\n');
        appendLine(sb, "Pipeline", ctx.datasourceName());
        appendLine(sb, "Environment", ctx.environmentName());
        appendLine(sb, "Version", ctx.deploymentVersion());
        if (details != null) {
            appendLine(sb, "Commit", details.commitSha());
            appendLine(sb, "Artifact", details.artifactRef());
            appendLine(sb, "CI run", details.runUrl());
        }
        appendSubmitterAndRisk(sb, ctx);
        var freeze = details != null ? details.activeFreezeReason() : null;
        sb.append("Freeze: ").append(freeze != null ? freeze : "none").append('\n');
        appendLine(sb, "Justification", ctx.justification());
        if (ctx.reviewUrl() != null) {
            sb.append('\n').append("Review in AccessFlow: ").append(ctx.reviewUrl());
        }
        return sb.toString();
    }

    private static void appendLine(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append(label).append(": ").append(value).append('\n');
        }
    }

    private static void appendSubmitterAndRisk(StringBuilder sb, NotificationContext ctx) {
        if (ctx.submitterDisplayName() != null || ctx.submitterEmail() != null) {
            sb.append("Submitted by: ")
                    .append(ctx.submitterDisplayName() != null
                            ? ctx.submitterDisplayName() : ctx.submitterEmail());
            if (ctx.submitterDisplayName() != null && ctx.submitterEmail() != null) {
                sb.append(" <").append(ctx.submitterEmail()).append('>');
            }
            sb.append('\n');
        }
        if (ctx.riskLevel() != null) {
            sb.append("AI risk: ").append(ctx.riskLevel().name());
            if (ctx.riskScore() != null) {
                sb.append(" (score: ").append(ctx.riskScore()).append(')');
            }
            sb.append('\n');
        }
    }
}
