package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditLogView;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.SystemSmtpView;
import com.bablsoft.accessflow.notifications.api.NotificationChannelService;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationChannelView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationHealthContributorTest {

    private static final Instant NOW = Instant.parse("2026-12-29T09:00:00Z");

    @Mock NotificationChannelService notificationChannelService;
    @Mock SystemSmtpService systemSmtpService;
    @Mock AuditLogService auditLogService;

    private final UUID orgId = UUID.randomUUID();
    private NotificationHealthContributor contributor;

    @BeforeEach
    void setUp() {
        contributor = new NotificationHealthContributor(notificationChannelService, systemSmtpService,
                auditLogService, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void declaresItsChecks() {
        assertThat(contributor.checks()).containsExactlyInAnyOrder(
                ConfigurationCheck.NOTIFICATION_NO_ACTIVE_CHANNEL,
                ConfigurationCheck.NOTIFICATION_DELIVERY_FAILING);
    }

    @Test
    void warnsWhenNoChannelWasEverCreated() {
        channels();
        when(systemSmtpService.findForOrganization(orgId)).thenReturn(Optional.empty());

        assertThat(contributor.findings(orgId)).containsExactly(noActiveChannel());
        assertThat(contributor.areas(orgId)).containsExactly(area(false));
    }

    @Test
    void warnsOnceTheLastChannelIsSwitchedOff() {
        channels(channel("ops", false));
        when(systemSmtpService.findForOrganization(orgId)).thenReturn(Optional.empty());

        assertThat(contributor.findings(orgId)).containsExactly(noActiveChannel());
        assertThat(contributor.areas(orgId)).containsExactly(area(true));
        verifyNoInteractions(auditLogService);
    }

    /** The dispatcher then sends email through it. Asked for its presence only, never its password. */
    @Test
    void staysQuietWhileSystemSmtpSendsTheEmail() {
        channels(channel("ops", false));
        when(systemSmtpService.findForOrganization(orgId)).thenReturn(Optional.of(new SystemSmtpView(
                orgId, "smtp", 25, null, false, "a@example.com", null, NOW)));

        assertThat(contributor.findings(orgId)).isEmpty();
        verify(systemSmtpService).findForOrganization(orgId);
        verifyNoMoreInteractions(systemSmtpService);
    }

    @Test
    void reportsEachActiveChannelThatGaveUpOnADelivery() {
        var failing = channel("ops", true);
        var healthy = channel("audit", true);
        channels(failing, healthy, channel("old", false));
        exhausted(failing, 3);
        exhausted(healthy, 0);

        var findings = contributor.findings(orgId);

        assertThat(findings).containsExactly(new ConfigurationFinding(
                ConfigurationCheck.NOTIFICATION_DELIVERY_FAILING, failing.id(), "ops",
                Map.of("failures", "3")));
        assertThat(findings.toString()).doesNotContain("hooks", "********");
        verifyNoMoreInteractions(auditLogService);
        verifyNoInteractions(systemSmtpService);
    }

    @Test
    void reportsASingleExhaustedDelivery() {
        var channel = channel("ops", true);
        channels(channel);
        exhausted(channel, 1);

        assertThat(contributor.findings(orgId)).hasSize(1);
    }

    private static ConfigurationFinding noActiveChannel() {
        return new ConfigurationFinding(
                ConfigurationCheck.NOTIFICATION_NO_ACTIVE_CHANNEL, null, null, null);
    }

    private static ConfigurationAreaState area(boolean configured) {
        return new ConfigurationAreaState(ConfigurationArea.NOTIFICATION_CHANNELS, configured);
    }

    private void channels(NotificationChannelView... channels) {
        when(notificationChannelService.list(orgId)).thenReturn(List.of(channels));
    }

    private void exhausted(NotificationChannelView channel, long count) {
        when(auditLogService.query(orgId,
                new AuditLogQuery(null, AuditAction.NOTIFICATION_DELIVERY_EXHAUSTED,
                        AuditResourceType.NOTIFICATION_CHANNEL, channel.id(),
                        Instant.parse("2026-12-28T09:00:00Z"), null),
                PageRequest.of(0, 1)))
                .thenReturn(new PageResponse<AuditLogView>(List.of(), 0, 1, count, (int) count));
    }

    private NotificationChannelView channel(String name, boolean active) {
        return new NotificationChannelView(UUID.randomUUID(), orgId, NotificationChannelType.WEBHOOK, name,
                Map.of("url", "https://hooks.example.com/T0/secret", "secret", "********"), active, NOW);
    }
}
