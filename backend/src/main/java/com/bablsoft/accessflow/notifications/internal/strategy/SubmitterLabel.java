package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;

/**
 * The label Slack, Discord, Teams and Telegram put on the person in the {@code submitter*} fields
 * of their generic lines. For {@code SENSITIVE_RESULT_EXPORTED} (#626) those fields carry the
 * exporter, who may not be the query's submitter.
 */
final class SubmitterLabel {

    private SubmitterLabel() {
    }

    static String of(NotificationContext ctx) {
        return ctx.eventType() == NotificationEventType.SENSITIVE_RESULT_EXPORTED
                ? "Exported by"
                : "Submitted by";
    }
}
