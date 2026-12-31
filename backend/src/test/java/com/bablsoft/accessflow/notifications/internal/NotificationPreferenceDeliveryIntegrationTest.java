package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.access.events.AccessRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stored preferences against the real inbox (#1484). Where a row must be missing, the dispatcher is called
 * directly rather than through an event, so that a missing row means "not written" and not "not written yet".
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NotificationPreferenceDeliveryIntegrationTest {

    @Autowired NotificationDispatcher dispatcher;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    private UUID organization;
    private UUID submitter;
    private UUID admin;
    private UUID datasource;
    private UUID query;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        organization = EscalationFixtures.organization(jdbc);
        submitter = EscalationFixtures.user(jdbc, organization);
        admin = EscalationFixtures.user(jdbc, organization);
        jdbc.update("UPDATE users SET role = 'ADMIN'::user_role_type WHERE id = ?", admin);
        var plan = EscalationFixtures.reviewPlan(jdbc, organization, null, null);
        datasource = EscalationFixtures.datasource(jdbc, organization, plan);
        query = EscalationFixtures.pendingQuery(jdbc, datasource, submitter, Instant.now(), null);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM access_grant_request WHERE organization_id = ?", organization);
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void aUserWithoutSettingsGetsTheInboxRow() {
        dispatch(NotificationEventType.QUERY_APPROVED);

        assertThat(inbox(submitter)).containsExactly("QUERY_APPROVED");
    }

    @Test
    void aUserWhoTurnedTheBellOffForTheCategoryGetsNone() {
        bellOff(submitter, "MY_REQUESTS");

        dispatch(NotificationEventType.QUERY_APPROVED);

        assertThat(inbox(submitter)).isEmpty();
    }

    /** The API refuses to store this, so the rows are written past it. */
    @Test
    void anAdminCannotMuteABreakGlassAlertWhateverIsStored() {
        bellOff(admin, "SECURITY_ALERTS");

        dispatch(NotificationEventType.BREAK_GLASS_EXECUTED);

        assertThat(inbox(admin)).containsExactly("BREAK_GLASS_EXECUTED");
    }

    /**
     * Deactivating a user revokes all their grants in one transaction, so their listeners start together,
     * more of them than the pool has connections. A handler that held one connection while it waited for
     * a second would block the rest, and rows would be lost.
     */
    @Test
    void aBurstOfAccessEventsWritesEveryInboxRow() {
        var requestId = approvedAccessRequest();
        var events = 40;

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            for (int i = 0; i < events; i++) {
                eventPublisher.publishEvent(new AccessRequestApprovedEvent(requestId, admin));
            }
        });

        Awaitility.await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(inbox(submitter)).hasSize(events)
                        .containsOnly("ACCESS_REQUEST_APPROVED"));
    }

    private UUID approvedAccessRequest() {
        var id = UUID.randomUUID();
        jdbc.update("INSERT INTO access_grant_request (id, organization_id, requester_id, datasource_id, "
                + "can_read, requested_duration, status) "
                + "VALUES (?, ?, ?, ?, true, 'PT4H', 'APPROVED'::access_grant_status)",
                id, organization, submitter, datasource);
        return id;
    }

    private void dispatch(NotificationEventType eventType) {
        dispatcher.dispatch(eventType, query, null, null, null);
    }

    private void bellOff(UUID userId, String category) {
        jdbc.update("INSERT INTO user_notification_preferences (user_id, organization_id) VALUES (?, ?)",
                userId, organization);
        jdbc.update("INSERT INTO user_notification_category_preferences (user_id, category, in_app) "
                + "VALUES (?, ?::notification_category, false)", userId, category);
    }

    private List<String> inbox(UUID userId) {
        return jdbc.queryForList("SELECT event_type FROM user_notifications WHERE user_id = ?",
                String.class, userId);
    }
}
