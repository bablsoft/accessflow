package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Shared field set for {@code GRANT_STALE} (#625), so Slack, Discord, Teams and Telegram show the
 * same lines in the same order. Nobody submitted anything: the {@code datasource*} fields carry the
 * granted resource, labelled by its kind, and the {@code submitter*} fields the grant holder, of
 * whom the event carries only the email. The wording is the over-provisioned access report's,
 * which the message links to. A grant that was never used has no day count and says so, because
 * a number there would read as an idle time. Only {@code NEVER_USED} and {@code STALE} grants are
 * nudged, so a missing day count is never the report's "not enough history yet".
 */
final class GrantStaleText {

    private GrantStaleText() {
    }

    static boolean applies(NotificationContext ctx) {
        return ctx.eventType() == NotificationEventType.GRANT_STALE;
    }

    static List<Map.Entry<String, String>> fields(NotificationContext ctx) {
        var fields = new ArrayList<Map.Entry<String, String>>();
        fields.add(Map.entry(resourceLabel(ctx.grantResourceKind()), dash(ctx.datasourceName())));
        fields.add(Map.entry("Grant holder", dash(ctx.submitterEmail())));
        fields.add(Map.entry("Last used", lastUsed(ctx.grantDaysSinceLastUse())));
        if (ctx.grantRecommendation() != null) {
            fields.add(Map.entry("Recommendation", recommendation(ctx.grantRecommendation())));
        }
        return fields;
    }

    private static String resourceLabel(GrantResourceKind kind) {
        return switch (kind) {
            case DATASOURCE -> "Datasource";
            case API_CONNECTOR -> "API connector";
            case null -> "Resource";
        };
    }

    private static String lastUsed(Long daysSinceLastUse) {
        if (daysSinceLastUse == null) {
            return "Never used";
        }
        return daysSinceLastUse == 1 ? "1 day ago" : daysSinceLastUse + " days ago";
    }

    private static String recommendation(GrantUsageRecommendation recommendation) {
        return switch (recommendation) {
            case INSUFFICIENT_DATA -> "Insufficient data";
            case NEVER_USED -> "Never used";
            case STALE -> "Stale";
            case OVER_SCOPED -> "Over-scoped";
            case ACTIVE -> "Active";
        };
    }

    private static String dash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }
}
