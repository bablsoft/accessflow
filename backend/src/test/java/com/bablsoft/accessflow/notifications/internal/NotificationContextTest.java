package com.bablsoft.accessflow.notifications.internal;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class NotificationContextTest {

    /**
     * Every component gets a value of its own, so one that is dropped, or swapped with another of the
     * same type, does not go unnoticed.
     */
    @Test
    void withRecipientsChangesNothingButTheRecipients() throws Exception {
        var components = NotificationContext.class.getRecordComponents();
        var values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            values[i] = value(components[i].getType(), i);
        }
        var original = NotificationContext.class.getDeclaredConstructor(
                        Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new))
                .newInstance(values);
        var others = List.of(NotificationPreferenceFixtures.recipient(UUID.randomUUID()));

        var changed = original.withRecipients(others);

        for (int i = 0; i < components.length; i++) {
            var expected = components[i].getName().equals("recipients") ? others : values[i];
            assertThat(components[i].getAccessor().invoke(changed))
                    .as(components[i].getName())
                    .isEqualTo(expected);
        }
    }

    private static Object value(Class<?> type, int i) {
        if (type == String.class) {
            return "value-" + i;
        } else if (type == UUID.class) {
            return new UUID(0, i);
        } else if (type == Integer.class) {
            return i;
        } else if (type == Long.class) {
            return (long) i;
        } else if (type == Double.class) {
            return (double) i;
        } else if (type == Boolean.class || type == boolean.class) {
            return true;
        } else if (type == Instant.class) {
            return Instant.ofEpochSecond(i);
        } else if (type == URI.class) {
            return URI.create("https://app.example.test/" + i);
        } else if (type == List.class) {
            return List.of();
        } else if (type.isEnum()) {
            return type.getEnumConstants()[0];
        } else if (type == WeeklyDigestData.class) {
            return new WeeklyDigestData(LocalDate.EPOCH, LocalDate.EPOCH, i, i, i, i);
        } else if (type == NotificationContext.DeploymentDetails.class) {
            return new NotificationContext.DeploymentDetails("sha", "artifact", "url", true, "reason");
        }
        return mock(type);
    }
}
