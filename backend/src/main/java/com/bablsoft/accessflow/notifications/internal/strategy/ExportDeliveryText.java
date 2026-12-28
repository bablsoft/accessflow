package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.internal.NotificationContext;

/**
 * The line Slack, Discord, Teams and Telegram add to {@code SENSITIVE_RESULT_EXPORTED} (#626) when
 * the result left as the CSV attached to a recurring-execution email. Nobody called the export
 * endpoint then: the person under "Exported by" is the mail's recipient, and without this line the
 * alert reads as if they had downloaded the result. The email says the same in a sentence.
 */
final class ExportDeliveryText {

    static final String LABEL = "Delivered as";
    static final String EMAIL_ATTACHMENT = "Results attachment on a recurring-execution email";

    /** What the compliance module publishes for the attachment; the endpoint is "endpoint". */
    private static final String EMAIL_ATTACHMENT_TRIGGER = "email_attachment";

    private ExportDeliveryText() {
    }

    static boolean applies(NotificationContext ctx) {
        return EMAIL_ATTACHMENT_TRIGGER.equals(ctx.exportTrigger());
    }
}
