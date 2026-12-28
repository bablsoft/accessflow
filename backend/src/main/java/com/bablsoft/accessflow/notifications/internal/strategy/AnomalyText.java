package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared field set for {@code ANOMALY_DETECTED} (UBA, AF-383), so Slack, Discord, Teams and Telegram
 * show the same lines in the same order. Nobody submitted anything: the {@code submitter*} fields
 * carry the flagged user, who is labelled as the user the anomaly is about and named as
 * {@link DataBudgetText} names its user — {@code Name (email)}. A display name is free text its
 * owner can edit; each channel escapes it like any other value.
 */
final class AnomalyText {

    private AnomalyText() {
    }

    static boolean applies(NotificationContext ctx) {
        return ctx.eventType() == NotificationEventType.ANOMALY_DETECTED;
    }

    static List<Map.Entry<String, String>> fields(NotificationContext ctx) {
        var fields = new ArrayList<Map.Entry<String, String>>();
        fields.add(Map.entry("Datasource", dash(ctx.datasourceName())));
        fields.add(Map.entry("User",
                dash(ChatValue.user(ctx.submitterDisplayName(), ctx.submitterEmail()))));
        var feature = ctx.anomalyFeature();
        if (feature != null && !feature.isBlank()) {
            fields.add(Map.entry("Anomaly", anomaly(feature, ctx.anomalyScore())));
        }
        return fields;
    }

    /** The feature and its score to one decimal, as the in-app anomaly toast shows it. */
    private static String anomaly(String feature, Double score) {
        return score == null
                ? feature
                : feature + " (score " + String.format(Locale.ROOT, "%.1f", score) + ")";
    }

    private static String dash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }
}
