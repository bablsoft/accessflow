package com.bablsoft.accessflow.notifications.internal.codec;

import com.bablsoft.accessflow.notifications.api.NotificationChannelConfigException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketingWebhookAuthTest {

    @Test
    void missingValueMeansHmac() {
        assertThat(TicketingWebhookAuth.fromConfig(null)).isEqualTo(TicketingWebhookAuth.HMAC);
    }

    @Test
    void readsEitherModeIgnoringCaseAndSurroundingWhitespace() {
        assertThat(TicketingWebhookAuth.fromConfig("HMAC")).isEqualTo(TicketingWebhookAuth.HMAC);
        assertThat(TicketingWebhookAuth.fromConfig(" token ")).isEqualTo(TicketingWebhookAuth.TOKEN);
    }

    @Test
    void refusesBlankNonStringAndUnknownValues() {
        for (Object value : new Object[]{"", "  ", 1, true, "basic"}) {
            assertThatThrownBy(() -> TicketingWebhookAuth.fromConfig(value))
                    .as("value " + value)
                    .isInstanceOf(NotificationChannelConfigException.class)
                    .hasMessageContaining("webhook_auth");
        }
    }
}
