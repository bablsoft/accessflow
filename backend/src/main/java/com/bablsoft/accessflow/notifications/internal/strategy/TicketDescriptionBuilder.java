package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.internal.NotificationContext;

/**
 * Shared summary / description rendering for the ticketing channels (AF-453). ServiceNow
 * ({@code short_description} / {@code description}) and Jira ({@code summary} /
 * {@code description}) get the same lines; {@link TicketText} says how each of them reads a value.
 * A deployment context (#991) renders the change-ticket shape: pipeline, environment, version, run
 * provenance and freeze status.
 *
 * <p>The summary is a plain one-line field on both systems, so its values are only put on one
 * line, and cut short when the headline would not fit the field. A new line of the description
 * must take its value through {@link Body#line} or {@link Body#value}, or the value is sent raw,
 * and must write a space before it: an escape that opens one value must not be glued to an
 * address that ends another.
 */
final class TicketDescriptionBuilder {

    /** What every value of a summary is first cut to when the headline does not fit the field. */
    static final int LONG_SUMMARY_VALUE_LENGTH = 128;

    /**
     * What every value is first cut to when the description would otherwise be longer than the
     * ticketing system accepts. The ten values of a change ticket still fit Jira at this length
     * with every character escaped.
     */
    static final int LONG_VALUE_LENGTH = 1_000;

    private TicketDescriptionBuilder() {
    }

    /**
     * The headline as {@code text} holds it. A field cuts what does not fit off the end, and the
     * end is where the headline says what happened: so when it would not fit, it is written again
     * with every value cut short, and shorter still until it fits. The ticket's own words are
     * never what is lost.
     */
    static String summary(NotificationContext ctx, TicketText text) {
        var summary = headline(ctx, Integer.MAX_VALUE);
        for (var length = LONG_SUMMARY_VALUE_LENGTH;
                summary.length() > text.summaryLimit() && length > 0; length /= 2) {
            summary = headline(ctx, length);
        }
        return summary;
    }

    private static String headline(NotificationContext ctx, int valueLength) {
        var hasDatasource = isPresent(ctx.datasourceName());
        var datasource = hasDatasource
                ? TicketText.oneLine(ctx.datasourceName(), valueLength)
                : "a datasource";
        var headline = switch (ctx.eventType()) {
            case DEPLOYMENT_SUBMITTED -> deploymentHeadline(ctx, "awaiting approval", valueLength);
            case DEPLOYMENT_APPROVED -> deploymentHeadline(ctx, "approved", valueLength);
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
        return "[AccessFlow] " + headline;
    }

    private static String deploymentHeadline(NotificationContext ctx, String state, int valueLength) {
        return "Deployment " + orUnknown(ctx.deploymentVersion(), valueLength) + " to "
                + orUnknown(ctx.environmentName(), valueLength) + " " + state + " ("
                + orUnknown(ctx.datasourceName(), valueLength) + ")";
    }

    private static String orUnknown(String value, int valueLength) {
        return isPresent(value) ? TicketText.oneLine(value, valueLength) : "unknown";
    }

    /**
     * The description as {@code text} reads it. When it would be longer than the system accepts,
     * which would lose the whole ticket, it is written again with every value cut short, and
     * shorter still until it fits.
     */
    static String description(NotificationContext ctx, TicketText text) {
        var description = render(ctx, new Body(text, Integer.MAX_VALUE));
        for (var length = LONG_VALUE_LENGTH;
                description.length() > text.descriptionLimit() && length > 0; length /= 4) {
            description = render(ctx, new Body(text, length));
        }
        return description;
    }

    private static String render(NotificationContext ctx, Body body) {
        if (ctx.queryRequestId() == null && ctx.deploymentRequestId() != null) {
            return deploymentDescription(ctx, body);
        }
        body.written("Event", ctx.eventType().name());
        if (ctx.queryRequestId() != null) {
            body.written("Query request", ctx.queryRequestId());
        }
        body.line("Datasource", ctx.datasourceName());
        appendSubmitterAndRisk(body, ctx);
        body.line("Justification", ctx.justification());
        body.line("Reviewer comment", ctx.reviewerComment());
        if (ctx.sqlPreview300() != null) {
            body.sqlPreview(ctx.sqlPreview300());
        }
        return body.endingWith(ctx);
    }

    private static String deploymentDescription(NotificationContext ctx, Body body) {
        var details = ctx.deployment();
        body.written("Event", ctx.eventType().name());
        body.written("Deployment request", ctx.deploymentRequestId());
        body.line("Pipeline", ctx.datasourceName());
        body.line("Environment", ctx.environmentName());
        body.line("Version", ctx.deploymentVersion());
        if (details != null) {
            body.line("Commit", details.commitSha());
            body.line("Artifact", details.artifactRef());
            body.line("CI run", details.runUrl());
        }
        appendSubmitterAndRisk(body, ctx);
        var freeze = details != null ? details.activeFreezeReason() : null;
        body.written("Freeze", freeze != null ? body.value(freeze) : "none");
        body.line("Justification", ctx.justification());
        return body.endingWith(ctx);
    }

    private static void appendSubmitterAndRisk(Body body, NotificationContext ctx) {
        var name = isPresent(ctx.submitterDisplayName()) ? ctx.submitterDisplayName() : null;
        var email = isPresent(ctx.submitterEmail()) ? ctx.submitterEmail() : null;
        if (name != null && email != null) {
            body.written("Submitted by", body.value(name) + " <" + body.value(email) + ">");
        } else {
            body.line("Submitted by", name != null ? name : email);
        }
        if (ctx.riskLevel() != null) {
            body.written("AI risk", ctx.riskScore() != null
                    ? ctx.riskLevel().name() + " (score: " + ctx.riskScore() + ")"
                    : ctx.riskLevel().name());
        }
    }

    /** True when the value has something to show: not only spaces or characters nobody sees. */
    private static boolean isPresent(String value) {
        return value != null && !ChatValue.BLANK.equals(ChatValue.singleLine(value));
    }

    /** The lines of one description. Whatever AccessFlow did not write goes through {@link #value}. */
    private static final class Body {

        private final StringBuilder lines = new StringBuilder();
        private final TicketText text;
        private final int valueLength;

        Body(TicketText text, int valueLength) {
            this.text = text;
            this.valueLength = valueLength;
        }

        /** {@code Label: value} for a value AccessFlow did not write; nothing when there is none. */
        void line(String label, String value) {
            if (isPresent(value)) {
                written(label, value(value));
            }
        }

        /** {@code Label: text} for text AccessFlow wrote, or a value already made plain. */
        void written(String label, Object written) {
            lines.append(label).append(": ").append(written).append('\n');
        }

        String value(String value) {
            return text.value(value, valueLength);
        }

        void sqlPreview(String sql) {
            lines.append('\n').append("Query preview:\n").append(text.sqlPreview(sql)).append('\n');
        }

        String endingWith(NotificationContext ctx) {
            if (ctx.reviewUrl() != null) {
                lines.append('\n').append("Review in AccessFlow: ").append(ctx.reviewUrl());
            }
            return lines.toString();
        }
    }
}
