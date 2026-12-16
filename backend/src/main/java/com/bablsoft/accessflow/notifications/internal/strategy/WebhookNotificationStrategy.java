package com.bablsoft.accessflow.notifications.internal.strategy;

import com.bablsoft.accessflow.audit.events.NotificationDeliveryExhaustedEvent;
import com.bablsoft.accessflow.core.api.OutboundTargetGuard;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationDeliveryException;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.NotificationContext;
import com.bablsoft.accessflow.notifications.internal.codec.ChannelConfigCodec;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsConfiguration;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
@Slf4j
class WebhookNotificationStrategy implements NotificationChannelStrategy {

    private static final int LAST_ERROR_MAX_LENGTH = 500;

    private final ChannelConfigCodec codec;
    private final WebhookPayloadFactory payloadFactory;
    private final RestClient restClient;
    private final TaskScheduler taskScheduler;
    private final NotificationsProperties properties;
    private final NotificationChannelRepository channelRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final OutboundTargetGuard outboundTargetGuard;

    WebhookNotificationStrategy(ChannelConfigCodec codec,
                                WebhookPayloadFactory payloadFactory,
                                @Qualifier(NotificationsConfiguration.NO_REDIRECT_REST_CLIENT)
                                RestClient restClient,
                                @Qualifier("notificationsTaskScheduler") TaskScheduler taskScheduler,
                                NotificationsProperties properties,
                                NotificationChannelRepository channelRepository,
                                ApplicationEventPublisher eventPublisher,
                                OutboundTargetGuard outboundTargetGuard) {
        this.codec = codec;
        this.payloadFactory = payloadFactory;
        this.restClient = restClient;
        this.taskScheduler = taskScheduler;
        this.properties = properties;
        this.channelRepository = channelRepository;
        this.eventPublisher = eventPublisher;
        this.outboundTargetGuard = outboundTargetGuard;
    }

    @Override
    public NotificationChannelType supports() {
        return NotificationChannelType.WEBHOOK;
    }

    @Override
    public void deliver(NotificationContext ctx, NotificationChannelEntity channel) {
        var body = payloadFactory.buildBody(ctx);
        attempt(channel.getId(), ctx.eventType(), body, 0);
    }

    @Override
    public void sendTest(NotificationChannelEntity channel, String optionalEmailOverride) {
        var body = payloadFactory.buildTestBody();
        attemptOnce(channel, NotificationEventType.TEST, body);
    }

    private void attempt(UUID channelId, NotificationEventType eventType, String body, int attempt) {
        var channel = channelRepository.findById(channelId).orElse(null);
        if (channel == null || !channel.isActive()) {
            log.debug("Skipping webhook retry for missing/inactive channel {}", channelId);
            return;
        }
        try {
            attemptOnce(channel, eventType, body);
        } catch (NotificationDeliveryException ex) {
            var nextDelay = nextRetryDelay(attempt);
            if (nextDelay == null) {
                log.error("Webhook delivery exhausted retries for channel {} ({})",
                        channelId, eventType, ex);
                publishExhaustedEvent(channel, eventType, attempt + 1, ex);
                return;
            }
            log.warn("Webhook delivery attempt {} failed for channel {} ({}); retrying in {}",
                    attempt + 1, channelId, eventType, nextDelay);
            taskScheduler.schedule(
                    () -> attempt(channelId, eventType, body, attempt + 1),
                    Instant.now().plus(nextDelay));
        }
    }

    private void publishExhaustedEvent(NotificationChannelEntity channel,
                                       NotificationEventType eventType,
                                       int attemptCount,
                                       NotificationDeliveryException ex) {
        try {
            eventPublisher.publishEvent(new NotificationDeliveryExhaustedEvent(
                    channel.getOrganizationId(),
                    channel.getId(),
                    NotificationChannelType.WEBHOOK.name(),
                    eventType.name(),
                    attemptCount,
                    extractHttpStatus(ex),
                    truncate(ex.getMessage())));
        } catch (RuntimeException publishEx) {
            log.error("Failed to publish NotificationDeliveryExhaustedEvent for channel {} ({})",
                    channel.getId(), eventType, publishEx);
        }
    }

    private static Integer extractHttpStatus(NotificationDeliveryException ex) {
        if (ex.getCause() instanceof RestClientResponseException rcre) {
            return rcre.getStatusCode().value();
        }
        return null;
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > LAST_ERROR_MAX_LENGTH
                ? message.substring(0, LAST_ERROR_MAX_LENGTH)
                : message;
    }

    private void attemptOnce(NotificationChannelEntity channel, NotificationEventType eventType,
                             String body) {
        var config = codec.decodeWebhook(channel.getConfigJson());
        var rejection = outboundTargetGuard.check(config.url());
        if (rejection.isPresent()) {
            throw new NotificationDeliveryException(
                    "Webhook target refused: " + rejection.get().code());
        }
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        var signature = "sha256=" + HmacSigner.sha256Hex(bytes, config.secretPlain());
        var deliveryId = UUID.randomUUID();
        try {
            restClient.post()
                    .uri(config.url())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-AccessFlow-Event", eventType.name())
                    .header("X-AccessFlow-Signature", signature)
                    .header("X-AccessFlow-Delivery", deliveryId.toString())
                    .body(bytes)
                    .retrieve()
                    .onStatus(HttpStatusCode::is3xxRedirection, (request, response) -> {
                        throw new NotificationDeliveryException("Webhook returned "
                                + response.getStatusCode().value() + "; redirects are not followed");
                    })
                    .toBodilessEntity();
            log.debug("Posted webhook {} delivery {} to {}", eventType, deliveryId, config.url());
        } catch (NotificationDeliveryException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            throw new NotificationDeliveryException(
                    "Webhook returned " + ex.getStatusCode().value(), ex);
        } catch (RuntimeException ex) {
            throw new NotificationDeliveryException("Webhook delivery failed", ex);
        }
    }

    private Duration nextRetryDelay(int attempt) {
        var schedule = List.of(
                properties.retry().first(),
                properties.retry().second(),
                properties.retry().third());
        if (attempt >= schedule.size()) {
            return null;
        }
        return schedule.get(attempt);
    }
}
