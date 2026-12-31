package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.EscalationFixtures;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationDigestItemRepository;
import com.bablsoft.accessflow.notifications.internal.scheduled.NotificationDigestJob;
import com.bablsoft.accessflow.notifications.internal.strategy.EmailNotificationStrategy;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Held emails from the dispatcher to the mail server (#1485). The job is built here instead of injected,
 * for its clock and to stay clear of the cluster lock that the bean shares with every other context.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class NotificationDigestIntegrationTest {

    @MockitoBean EmailNotificationStrategy.MailSenderFactory mailSenderFactory;
    @Autowired NotificationDispatcher dispatcher;
    @Autowired NotificationDigestItemRepository digestItems;
    @Autowired NotificationDigestDispatchService dispatchService;
    @Autowired NotificationsProperties properties;
    @Autowired JdbcTemplate jdbc;

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private UUID submitter;
    private UUID query;

    @BeforeEach
    void setUp() {
        EscalationFixtures.cleanup(jdbc);
        var organization = EscalationFixtures.organization(jdbc);
        submitter = EscalationFixtures.user(jdbc, organization);
        var plan = EscalationFixtures.reviewPlan(jdbc, organization, null, null);
        var datasource = EscalationFixtures.datasource(jdbc, organization, plan);
        query = EscalationFixtures.pendingQuery(jdbc, datasource, submitter, Instant.now(), null);
        jdbc.update("INSERT INTO system_smtp_config (id, organization_id, host, port, from_address) "
                + "VALUES (?, ?, 'smtp.example.test', 25, 'accessflow@example.test')",
                UUID.randomUUID(), organization);
        jdbc.update("INSERT INTO user_notification_preferences (user_id, organization_id) VALUES (?, ?)",
                submitter, organization);
        jdbc.update("INSERT INTO user_notification_category_preferences (user_id, category, email_mode) "
                + "VALUES (?, 'MY_REQUESTS', 'DAILY_DIGEST')", submitter);
        when(mailSenderFactory.create(any())).thenReturn(sender);
        when(sender.createMimeMessage()).thenAnswer(call ->
                new MimeMessage(Session.getInstance(new Properties())));
    }

    @AfterEach
    void tearDown() {
        EscalationFixtures.cleanup(jdbc);
    }

    @Test
    void twoHeldEmailsArriveAsOneSummary() throws Exception {
        dispatch(NotificationEventType.QUERY_APPROVED);
        dispatch(NotificationEventType.QUERY_REJECTED);

        jobAt(Instant.now()).run();
        verify(sender, never()).send(any(MimeMessage.class));
        assertThat(digestItems.count()).isEqualTo(2);
        var subjects = digestItems.findAll().stream().map(item -> item.getSubject()).toList();

        jobAt(tomorrow()).run();
        jobAt(tomorrow()).run();

        var sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(sent.capture());
        var message = sent.getValue();
        assertThat(message.getAllRecipients()).hasSize(1);
        assertThat(message.getAllRecipients()[0]).hasToString(
                jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, submitter));
        assertThat(message.getSubject()).isEqualTo("[AccessFlow] Your notification summary (2)");
        assertThat(subjects).hasSize(2).doesNotHaveDuplicates();
        assertThat(html(message)).contains(subjects).contains("/queries/" + query);
        assertThat(digestItems.count()).isZero();
        assertThat(inbox()).containsExactlyInAnyOrder("QUERY_APPROVED", "QUERY_REJECTED");
    }

    @Test
    void aFailedSendIsRetriedOnTheNextRun() {
        dispatch(NotificationEventType.QUERY_APPROVED);
        doThrow(new MailSendException("down")).when(sender).send(any(MimeMessage.class));

        jobAt(tomorrow()).run();
        assertThat(digestItems.count()).isEqualTo(1);

        doNothing().when(sender).send(any(MimeMessage.class));
        jobAt(tomorrow()).run();

        verify(sender, times(2)).send(any(MimeMessage.class));
        assertThat(digestItems.count()).isZero();
    }

    @Test
    void anEmailThatStayedUndeliverableIsDropped() {
        dispatch(NotificationEventType.QUERY_APPROVED);
        doThrow(new MailSendException("down")).when(sender).send(any(MimeMessage.class));

        jobAt(tomorrow().plus(properties.digest().maxAge())).run();

        verify(sender).send(any(MimeMessage.class));
        assertThat(digestItems.count()).isZero();
    }

    /** Two replicas at once, as when a run outlives the cluster lock. */
    @Test
    void aSecondReplicaWaitsAndThenFindsNothing() throws Exception {
        dispatch(NotificationEventType.QUERY_APPROVED);
        var sending = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            sending.countDown();
            return release.await(30, TimeUnit.SECONDS);
        }).when(sender).send(any(MimeMessage.class));

        try (var replicas = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = replicas.submit(() -> dispatchService.flush(submitter, tomorrow(), Set.of()));
            assertThat(sending.await(30, TimeUnit.SECONDS)).isTrue();
            var second = replicas.submit(() -> dispatchService.flush(submitter, tomorrow(), Set.of()));
            assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();

            assertThat(first.get(30, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(30, TimeUnit.SECONDS)).isFalse();
        }

        verify(sender).send(any(MimeMessage.class));
    }

    private void dispatch(NotificationEventType eventType) {
        dispatcher.dispatch(eventType, query, null, null, null);
    }

    private NotificationDigestJob jobAt(Instant now) {
        return new NotificationDigestJob(digestItems, dispatchService, properties,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    /** Past the next digest hour whatever the time is now. */
    private static Instant tomorrow() {
        return Instant.now().plus(Duration.ofDays(1)).plusSeconds(60);
    }

    private List<String> inbox() {
        return jdbc.queryForList("SELECT event_type FROM user_notifications WHERE user_id = ?",
                String.class, submitter);
    }

    private static String html(Part part) throws Exception {
        if (part.getContent() instanceof Multipart multipart) {
            var text = new StringBuilder();
            for (int i = 0; i < multipart.getCount(); i++) {
                text.append(html(multipart.getBodyPart(i)));
            }
            return text.toString();
        }
        return part.getContent().toString();
    }
}
