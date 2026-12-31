package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.api.SlackAppConfigService;
import com.bablsoft.accessflow.notifications.api.UpsertSlackAppConfigCommand;
import com.bablsoft.accessflow.notifications.internal.strategy.SlackBotMessenger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * A personal Slack message (#1486) from the stored settings to the call to Slack. The organization has no
 * Slack channel, so every call is a direct message. The dispatcher is called directly, so a call that is
 * missing was not made, rather than not made yet.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class SlackDirectMessageIntegrationTest {

    @Autowired NotificationDispatcher dispatcher;
    @Autowired SlackAppConfigService slackAppConfigService;
    @Autowired SlackLinkService slackLinkService;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SlackBotMessenger botMessenger;

    private UUID organization;
    private UUID submitter;
    private UUID query;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        organization = EscalationFixtures.organization(jdbc);
        submitter = EscalationFixtures.user(jdbc, organization);
        var datasource = EscalationFixtures.datasource(jdbc, organization,
                EscalationFixtures.reviewPlan(jdbc, organization, null, null));
        query = EscalationFixtures.pendingQuery(jdbc, datasource, submitter, Instant.now(), null);
        slackAppConfigService.upsert(organization, new UpsertSlackAppConfigCommand(
                "A-" + organization, "C-default", "xoxb-token", "signing-secret", true));
        jdbc.update("INSERT INTO user_slack_mapping (id, organization_id, user_id, slack_user_id) "
                + "VALUES (?, ?, ?, 'U-submitter')", UUID.randomUUID(), organization, submitter);
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void aLinkedUserWhoNeverAskedGetsNone() {
        dispatchApproved();

        verifyNoInteractions(botMessenger);
    }

    @Test
    void aLinkedUserWhoAskedGetsOne() {
        switchOn();

        dispatchApproved();

        verify(botMessenger).postMessage(eq("xoxb-token"), eq("U-submitter"), contains("Query Approved"), any());
        verifyNoMoreInteractions(botMessenger);
    }

    @Test
    void noneIsSentDuringQuietHours() {
        switchOn();
        var now = LocalTime.now(ZoneOffset.UTC);
        jdbc.update("UPDATE user_notification_preferences SET quiet_hours_start = ?, quiet_hours_end = ? "
                + "WHERE user_id = ?", now.minusHours(1), now.plusHours(1), submitter);

        dispatchApproved();

        verifyNoInteractions(botMessenger);
    }

    @Test
    void noneIsSentAfterTheAccountIsUnlinked() {
        switchOn();
        slackLinkService.unlink(submitter);

        dispatchApproved();

        verifyNoInteractions(botMessenger);
    }

    private void switchOn() {
        jdbc.update("INSERT INTO user_notification_preferences (user_id, organization_id) VALUES (?, ?)",
                submitter, organization);
        jdbc.update("INSERT INTO user_notification_category_preferences (user_id, category, slack_dm) "
                + "VALUES (?, 'MY_REQUESTS', true)", submitter);
    }

    private void dispatchApproved() {
        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, query, null, null, null);
    }
}
