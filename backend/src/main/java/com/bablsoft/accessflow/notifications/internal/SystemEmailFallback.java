package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.api.SystemSmtpSendingConfig;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.notifications.internal.codec.EmailChannelConfig;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Routes email notification events through the organization's system SMTP when no per-channel
 * EMAIL configuration is configured. Failures are isolated from the workflow state machine.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class SystemEmailFallback {

    private final SystemSmtpService systemSmtpService;
    private final EmailNotificationStrategy emailStrategy;

    void deliverIfPossible(NotificationContext ctx) {
        if (ctx == null || ctx.organizationId() == null) {
            return;
        }
        try {
            // Resolving decrypts the stored password, which throws once the encryption key changed.
            var config = resolveConfig(ctx.organizationId()).orElse(null);
            if (config == null) {
                log.debug("System SMTP fallback skipped for {} on query {} — not configured for org {}",
                        ctx.eventType(), ctx.queryRequestId(), ctx.organizationId());
                return;
            }
            emailStrategy.deliverInternal(ctx, config);
        } catch (RuntimeException ex) {
            log.error("System SMTP fallback delivery failed for {} on query {} in org {}",
                    ctx.eventType(), ctx.queryRequestId(), ctx.organizationId(), ex);
        }
    }

    /** Does not decrypt the stored password, unlike {@link #resolveConfig}. */
    boolean isConfigured(UUID organizationId) {
        return systemSmtpService.findForOrganization(organizationId).isPresent();
    }

    Optional<EmailChannelConfig> resolveConfig(UUID organizationId) {
        return systemSmtpService.resolveSendingConfig(organizationId)
                .map(SystemEmailFallback::toEmailChannelConfig);
    }

    private static EmailChannelConfig toEmailChannelConfig(SystemSmtpSendingConfig c) {
        return new EmailChannelConfig(
                c.host(),
                c.port(),
                c.username(),
                c.plaintextPassword(),
                c.tls(),
                c.fromAddress(),
                c.fromName());
    }
}
