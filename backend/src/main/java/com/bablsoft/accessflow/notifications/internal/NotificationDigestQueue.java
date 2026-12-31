package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.notifications.internal.DeliveryPlan.HeldEmail;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Stores held emails until {@link NotificationDigestDispatchService} sends them (#1485). A row carries
 * the rendered subject and the link, so that nothing has to be looked up again later.
 */
@Component
@RequiredArgsConstructor
class NotificationDigestQueue {

    private final NotificationDigestItemRepository repository;
    private final EmailNotificationStrategy emailStrategy;

    /** All rows or none: the repository saves them in one transaction. */
    void enqueue(NotificationContext ctx, List<HeldEmail> held, Instant now) {
        if (MandatoryNotifications.isMandatory(ctx)) {
            throw new IllegalArgumentException(ctx.eventType() + " is mandatory and cannot be held");
        }
        var category = NotificationCategories.of(ctx.eventType()).orElseThrow();
        var subject = emailStrategy.subjectFor(ctx);
        var linkUrl = ctx.reviewUrl() != null ? ctx.reviewUrl().toString() : null;
        repository.saveAll(held.stream().map(email -> {
            var item = new NotificationDigestItemEntity();
            item.setId(UUID.randomUUID());
            item.setUserId(email.recipient().userId());
            item.setOrganizationId(ctx.organizationId());
            item.setEventType(ctx.eventType());
            item.setCategory(category);
            item.setSubject(subject);
            item.setLinkUrl(linkUrl);
            item.setDeliverAfter(email.deliverAfter());
            item.setCreatedAt(now);
            return item;
        }).toList());
    }
}
