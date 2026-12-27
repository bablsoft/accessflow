package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExportDeliveryTextTest {

    /** The attachment is the one export nobody asked the export endpoint for. */
    @Test
    void appliesOnlyToAResultThatLeftAsAnEmailAttachment() {
        assertThat(ExportDeliveryText.applies(ctx("email_attachment"))).isTrue();
        assertThat(ExportDeliveryText.applies(ctx("endpoint"))).isFalse();
        assertThat(ExportDeliveryText.applies(ctx(null))).isFalse();
    }

    /** The same fact is told by email in a sentence; the chat line must not drift from it. */
    @Test
    void saysWhatTheEmailSays() {
        var messages = new ReloadableResourceBundleMessageSource();
        messages.setBasename("classpath:i18n/messages");
        messages.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messages.setFallbackToSystemLocale(false);
        var value = ExportDeliveryText.EMAIL_ATTACHMENT;

        assertThat(ExportDeliveryText.LABEL + " a " + value.substring(0, 1).toLowerCase(Locale.ROOT)
                + value.substring(1) + ".")
                .as("the chat label and value, read as the email's sentence")
                .isEqualTo(messages.getMessage(
                        "notification.email.sensitive_result_exported.trigger_email", null,
                        Locale.ENGLISH));
    }

    private static NotificationContext ctx(String trigger) {
        var ctx = mock(NotificationContext.class);
        when(ctx.exportTrigger()).thenReturn(trigger);
        return ctx;
    }
}
