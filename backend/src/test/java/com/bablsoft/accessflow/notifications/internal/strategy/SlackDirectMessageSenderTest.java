package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DecryptedSlackApp;
import com.bablsoft.accessflow.notifications.internal.DefaultSlackAppConfigService;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.UserSlackMappingEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserSlackMappingRepository;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.element.ButtonElement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SlackDirectMessageSenderTest {

    private static final String TOKEN = "xoxb-token";

    @Mock DefaultSlackAppConfigService appConfigService;
    @Mock UserSlackMappingRepository mappingRepository;
    @Mock SlackBotMessenger botMessenger;
    @Captor ArgumentCaptor<List<LayoutBlock>> blocks;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final NotificationContext ctx = querySubmitted();
    private SlackDirectMessageSender sender;

    @BeforeEach
    void setUp() {
        sender = new SlackDirectMessageSender(appConfigService, mappingRepository, new SlackBlockKitFactory(),
                botMessenger);
    }

    @Test
    void whereNobodyAskedNothingIsLookedUp() {
        sender.send(ctx, Set.of());

        verifyNoInteractions(appConfigService, mappingRepository, botMessenger);
    }

    @Test
    void withoutASlackAppNothingIsSent() {
        when(appConfigService.findActiveByOrg(organizationId)).thenReturn(Optional.empty());

        sender.send(ctx, Set.of(alice));

        verifyNoInteractions(mappingRepository, botMessenger);
    }

    @Test
    void withoutALinkedAccountNothingIsSent() {
        activeApp();
        when(mappingRepository.findAllByUserIdIn(Set.of(alice))).thenReturn(List.of());

        sender.send(ctx, Set.of(alice));

        verifyNoInteractions(botMessenger);
    }

    @Test
    void theMessageGoesToTheSlackUserAndHasALinkButNoDecisionButtons() {
        activeApp();
        when(mappingRepository.findAllByUserIdIn(Set.of(alice))).thenReturn(List.of(mapping(alice, "U-alice")));

        sender.send(ctx, Set.of(alice));

        verify(botMessenger).postMessage(eq(TOKEN), eq("U-alice"), contains("New Query Awaiting Review"),
                blocks.capture());
        assertThat(blocks.getValue()).filteredOn(ActionsBlock.class::isInstance).singleElement()
                .satisfies(block -> assertThat(((ActionsBlock) block).getElements()).singleElement()
                        .satisfies(button -> {
                            assertThat(((ButtonElement) button).getActionId()).isNull();
                            assertThat(((ButtonElement) button).getUrl())
                                    .isEqualTo("https://app.example.com/queries/abc");
                        }));
    }

    @Test
    void oneFailedMessageDoesNotStopTheNext() {
        activeApp();
        when(mappingRepository.findAllByUserIdIn(Set.of(alice, bob)))
                .thenReturn(List.of(mapping(alice, "U-alice"), mapping(bob, "U-bob")));
        doThrow(new NotificationDeliveryException("messages_tab_disabled"))
                .when(botMessenger).postMessage(anyString(), eq("U-alice"), anyString(), any());

        sender.send(ctx, Set.of(alice, bob));

        verify(botMessenger).postMessage(eq(TOKEN), eq("U-alice"), anyString(), any());
        verify(botMessenger).postMessage(eq(TOKEN), eq("U-bob"), anyString(), any());
    }

    @Test
    void anUnexpectedErrorDoesNotStopTheNextEither() {
        activeApp();
        when(mappingRepository.findAllByUserIdIn(Set.of(alice, bob)))
                .thenReturn(List.of(mapping(alice, "U-alice"), mapping(bob, "U-bob")));
        doThrow(new IllegalStateException("not JSON"))
                .when(botMessenger).postMessage(anyString(), eq("U-alice"), anyString(), any());

        sender.send(ctx, Set.of(alice, bob));

        verify(botMessenger).postMessage(eq(TOKEN), eq("U-bob"), anyString(), any());
    }

    private void activeApp() {
        when(appConfigService.findActiveByOrg(organizationId)).thenReturn(Optional.of(
                new DecryptedSlackApp(organizationId, "A1", TOKEN, "secret", "C-default")));
    }

    private static UserSlackMappingEntity mapping(UUID userId, String slackUserId) {
        var mapping = new UserSlackMappingEntity();
        mapping.setUserId(userId);
        mapping.setSlackUserId(slackUserId);
        return mapping;
    }

    private NotificationContext querySubmitted() {
        return new NotificationContext(
                NotificationEventType.QUERY_SUBMITTED, organizationId, UUID.randomUUID(),
                null, null, null, null, null, null, null,
                UUID.randomUUID(), "Production",
                UUID.randomUUID(), "carol@example.com", "Carol", null,
                null, null, null,
                URI.create("https://app.example.com/queries/abc"),
                List.of(), Instant.now(), "en",
                null);
    }
}
