package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.notifications.api.NotificationChannelService;
import com.bablsoft.accessflow.notifications.api.NotificationChannelView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reports an organization whose notifications stay inside the app, and channels that gave up on a
 * delivery in the last day (#1464).
 *
 * <p>Nothing is stored on the channel about its deliveries, so those come from the audit log. Only
 * webhook, PagerDuty and ticketing channels write that row; a failure on any other type is not seen.
 */
@Component
@RequiredArgsConstructor
class NotificationHealthContributor implements ConfigurationHealthContributor {

    private static final Duration WINDOW = Duration.ofHours(24);
    /** Only the total is read, so one row is enough. */
    private static final PageRequest COUNT_ONLY = PageRequest.of(0, 1);

    private final NotificationChannelService notificationChannelService;
    private final SystemSmtpService systemSmtpService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    public Set<ConfigurationCheck> checks() {
        return EnumSet.of(
                ConfigurationCheck.NOTIFICATION_NO_ACTIVE_CHANNEL,
                ConfigurationCheck.NOTIFICATION_DELIVERY_FAILING);
    }

    @Override
    public List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of(new ConfigurationAreaState(ConfigurationArea.NOTIFICATION_CHANNELS,
                !notificationChannelService.list(organizationId).isEmpty()));
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var active = notificationChannelService.list(organizationId).stream()
                .filter(NotificationChannelView::active)
                .toList();
        if (active.isEmpty()) {
            // Without an email channel the dispatcher sends email through the system SMTP.
            return systemSmtpService.findForOrganization(organizationId).isPresent()
                    ? List.of()
                    : List.of(new ConfigurationFinding(
                            ConfigurationCheck.NOTIFICATION_NO_ACTIVE_CHANNEL, null, null, null));
        }
        var since = clock.instant().minus(WINDOW);
        var findings = new ArrayList<ConfigurationFinding>();
        for (var channel : active) {
            var failures = exhaustedDeliveries(organizationId, channel.id(), since);
            if (failures > 0) {
                findings.add(new ConfigurationFinding(ConfigurationCheck.NOTIFICATION_DELIVERY_FAILING,
                        channel.id(), channel.name(), Map.of("failures", String.valueOf(failures))));
            }
        }
        return findings;
    }

    private long exhaustedDeliveries(UUID organizationId, UUID channelId, Instant since) {
        var query = new AuditLogQuery(null, AuditAction.NOTIFICATION_DELIVERY_EXHAUSTED,
                AuditResourceType.NOTIFICATION_CHANNEL, channelId, since, null);
        return auditLogService.query(organizationId, query, COUNT_ONLY).totalElements();
    }
}
