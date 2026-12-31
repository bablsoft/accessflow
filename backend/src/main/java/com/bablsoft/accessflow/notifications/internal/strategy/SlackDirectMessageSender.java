package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.notifications.internal.DefaultSlackAppConfigService;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.UserSlackMappingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/**
 * Sends one notification as a personal Slack message to the users who asked for it (#1486). It needs the
 * organization's Slack app, because an incoming webhook cannot address a person, and the recipient's
 * linked Slack account. A recipient without one is skipped.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SlackDirectMessageSender {

    private final DefaultSlackAppConfigService appConfigService;
    private final UserSlackMappingRepository mappingRepository;
    private final SlackBlockKitFactory blockKitFactory;
    private final SlackBotMessenger botMessenger;

    public void send(NotificationContext ctx, Set<UUID> recipientUserIds) {
        if (recipientUserIds.isEmpty()) {
            return;
        }
        var app = appConfigService.findActiveByOrg(ctx.organizationId()).orElse(null);
        if (app == null) {
            return;
        }
        var mappings = mappingRepository.findAllByUserIdIn(recipientUserIds);
        if (mappings.isEmpty()) {
            return;
        }
        var text = blockKitFactory.fallbackText(ctx);
        var blocks = blockKitFactory.buildBlocks(ctx, false);
        for (var mapping : mappings) {
            try {
                // Given a user id as the channel, Slack posts to the app's direct messages with that user.
                botMessenger.postMessage(app.botToken(), mapping.getSlackUserId(), text, blocks);
            } catch (RuntimeException ex) {
                // Any failure, also an answer Slack's client cannot read: the next recipient still gets theirs.
                log.warn("Failed to send {} as a Slack direct message to user {}",
                        ctx.eventType(), mapping.getUserId(), ex);
            }
        }
    }
}
