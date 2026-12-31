package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.internal.codec.ChannelConfigCodec;
import com.bablsoft.accessflow.notifications.internal.codec.EmailChannelConfig;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationDigestItemEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.io.IOException;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Sends one user the summary of their held emails (#1485). It mails the user directly and never goes
 * through {@link NotificationDispatcher}, so a digest writes no inbox row and reaches no shared channel.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationDigestDispatchService {

    static final int MAX_LINES = 100;
    private static final String TEMPLATE = "email/notification-digest";

    private final NotificationDigestItemRepository repository;
    private final UserQueryService userQueryService;
    private final NotificationChannelRepository channelRepository;
    private final ChannelConfigCodec codec;
    private final SystemEmailFallback systemEmailFallback;
    private final LocalizationConfigService localizationConfigService;
    private final EmailNotificationStrategy emailStrategy;
    private final SpringTemplateEngine templateEngine;
    private final MessageSource messageSource;
    private final NotificationsProperties properties;

    /**
     * Send everything that is due, then delete it. A failed send throws and leaves the items for the next
     * run. So does a commit that fails after the send, and the user then gets the same summary again.
     *
     * @param unreachable organizations whose mail server already failed in this run; their items stay
     * @return whether the items were handed to the mail server
     * @throws MailServerUnreachableException when the failure is the mail server's, not this email's
     */
    @Transactional
    public boolean flush(UUID userId, Instant now, Set<UUID> unreachable) {
        var items = repository.findDueForUpdate(userId, now);
        if (items.isEmpty()) {
            return false;
        }
        var user = userQueryService.findById(userId).filter(UserView::active).orElse(null);
        if (user == null) {
            log.info("Dropping {} held email(s) of inactive user {}", items.size(), userId);
            delete(items);
            return false;
        }
        if (unreachable.contains(user.organizationId())) {
            return false;
        }
        var config = smtpConfig(user.organizationId()).orElse(null);
        if (config == null) {
            log.debug("Keeping {} held email(s) of user {}: organization {} has no way to send email",
                    items.size(), userId, user.organizationId());
            return false;
        }
        var locale = Locale.forLanguageTag(
                localizationConfigService.getOrDefault(user.organizationId()).defaultLanguage());
        var subject = messageSource.getMessage("notification.email.subject.notification_digest",
                new Object[]{items.size()}, locale);
        var html = render(items, locale);
        try {
            emailStrategy.sendDigest(config,
                    new RecipientView(user.id(), user.email(), user.displayName()), subject, html);
        } catch (NotificationDeliveryException ex) {
            if (isMailServerFailure(ex.getCause())) {
                throw new MailServerUnreachableException(user.organizationId(), ex);
            }
            throw ex;
        }
        delete(items);
        return true;
    }

    /**
     * A refused login, a failed connection (no message was tried) or a connection that broke or timed out,
     * as opposed to a server that answered and refused this message.
     */
    private static boolean isMailServerFailure(Throwable cause) {
        if (cause instanceof MailAuthenticationException) {
            return true;
        }
        return cause instanceof MailSendException send && (send.getFailedMessages().isEmpty()
                || send.getFailedMessages().values().stream()
                        .anyMatch(failure -> NestedExceptionUtils.getMostSpecificCause(failure) instanceof IOException));
    }

    /** Only what was loaded: an item that became due since then is not in the email. */
    private void delete(List<NotificationDigestItemEntity> items) {
        repository.deleteAllByIdInBatch(items.stream().map(NotificationDigestItemEntity::getId).toList());
    }

    private Optional<EmailChannelConfig> smtpConfig(UUID organizationId) {
        return channelRepository.findAllByOrganizationIdAndActiveTrue(organizationId).stream()
                .filter(channel -> channel.getChannelType() == NotificationChannelType.EMAIL)
                .min(Comparator.comparing(NotificationChannelEntity::getCreatedAt))
                .map(channel -> codec.decodeEmail(channel.getConfigJson()))
                .or(() -> systemEmailFallback.resolveConfig(organizationId));
    }

    private String render(List<NotificationDigestItemEntity> items, Locale locale) {
        var groups = items.stream()
                .limit(MAX_LINES)
                .collect(Collectors.groupingBy(NotificationDigestItemEntity::getCategory,
                        () -> new EnumMap<>(NotificationCategory.class), Collectors.toList()))
                .entrySet().stream()
                .map(entry -> new Group(messageSource.getMessage(headingKey(entry.getKey()), null, locale),
                        entry.getValue().stream()
                                .map(item -> new Line(item.getSubject(), item.getLinkUrl()))
                                .toList()))
                .toList();
        var context = new Context(locale);
        context.setVariable("groups", groups);
        context.setVariable("moreCount", Math.max(0, items.size() - MAX_LINES));
        context.setVariable("appUrl", appUrl());
        return templateEngine.process(TEMPLATE, context);
    }

    private String appUrl() {
        var base = properties.publicBaseUrl().toString();
        return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + "/dashboard";
    }

    private static String headingKey(NotificationCategory category) {
        return switch (category) {
            case REVIEW_REQUESTS -> "notification.email.notification_digest.category.review_requests";
            case REVIEW_REMINDERS -> "notification.email.notification_digest.category.review_reminders";
            case MY_REQUESTS -> "notification.email.notification_digest.category.my_requests";
            case ACCESS_AND_LIMITS -> "notification.email.notification_digest.category.access_and_limits";
            case OPERATIONAL_ALERTS -> "notification.email.notification_digest.category.operational_alerts";
            case SECURITY_ALERTS -> "notification.email.notification_digest.category.security_alerts";
        };
    }

    /** One category of the email. Public, with {@link Line}, because the template reads them. */
    public record Group(String heading, List<Line> lines) {
    }

    /** {@code url} is null for a notification that has no page of its own. */
    public record Line(String subject, String url) {
    }
}
