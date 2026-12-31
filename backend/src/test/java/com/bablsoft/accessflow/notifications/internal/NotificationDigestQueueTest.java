package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DeliveryPlan.HeldEmail;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.NOON;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.context;
import static com.bablsoft.accessflow.notifications.internal.NotificationPreferenceFixtures.recipient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationDigestQueueTest {

    private static final Instant LATER = NOON.plusSeconds(3600);

    @Mock NotificationDigestItemRepository repository;
    @Mock EmailNotificationStrategy emailStrategy;
    @InjectMocks NotificationDigestQueue queue;
    @Captor ArgumentCaptor<Iterable<NotificationDigestItemEntity>> saved;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void storesOneRowPerRecipient() {
        var organizationId = UUID.randomUUID();
        var ctx = new NotificationContext(NotificationEventType.QUERY_APPROVED, organizationId,
                UUID.randomUUID(), null, null, null, null, null, null, null, UUID.randomUUID(), "ds",
                alice, null, null, null, null, null, null, URI.create("https://app.example.test/queries/1"),
                List.of(recipient(alice), recipient(bob)), NOON, "en", null);
        when(emailStrategy.subjectFor(ctx)).thenReturn("Query approved in ds");

        queue.enqueue(ctx, List.of(new HeldEmail(recipient(alice), LATER),
                new HeldEmail(recipient(bob), LATER.plusSeconds(1))), NOON);

        verify(repository).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(2).allSatisfy(item -> {
            assertThat(item.getId()).isNotNull();
            assertThat(item.getOrganizationId()).isEqualTo(organizationId);
            assertThat(item.getEventType()).isEqualTo(NotificationEventType.QUERY_APPROVED);
            assertThat(item.getCategory()).isEqualTo(NotificationCategory.MY_REQUESTS);
            assertThat(item.getSubject()).isEqualTo("Query approved in ds");
            assertThat(item.getLinkUrl()).isEqualTo("https://app.example.test/queries/1");
            assertThat(item.getCreatedAt()).isEqualTo(NOON);
        });
        assertThat(saved.getValue()).extracting(NotificationDigestItemEntity::getUserId)
                .containsExactly(alice, bob);
        assertThat(saved.getValue()).extracting(NotificationDigestItemEntity::getDeliverAfter)
                .containsExactly(LATER, LATER.plusSeconds(1));
    }

    @Test
    void aNotificationWithoutAPageHasNoLink() {
        var ctx = context(NotificationEventType.QUERY_APPROVED, false, List.of(recipient(alice)));
        when(emailStrategy.subjectFor(ctx)).thenReturn("Query approved");

        queue.enqueue(ctx, List.of(new HeldEmail(recipient(alice), LATER)), NOON);

        verify(repository).saveAll(saved.capture());
        assertThat(saved.getValue()).singleElement()
                .satisfies(item -> assertThat(item.getLinkUrl()).isNull());
    }

    @Test
    void refusesAMandatoryNotification() {
        var held = List.of(new HeldEmail(recipient(alice), LATER));
        var alert = context(NotificationEventType.AI_HIGH_RISK, false, List.of(recipient(alice)));
        var breakGlass = context(NotificationEventType.QUERY_EXECUTED, true, List.of(recipient(alice)));

        assertThatThrownBy(() -> queue.enqueue(alert, held, NOON)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queue.enqueue(breakGlass, held, NOON))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository);
    }
}
