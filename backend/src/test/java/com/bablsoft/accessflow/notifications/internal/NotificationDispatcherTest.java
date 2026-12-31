package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationChannelType;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.DeliveryPlan.HeldEmail;
import com.bablsoft.accessflow.notifications.internal.persistence.entity.NotificationChannelEntity;
import com.bablsoft.accessflow.notifications.internal.persistence.repo.NotificationChannelRepository;
import com.bablsoft.accessflow.notifications.internal.strategy.NotificationChannelStrategy;
import com.bablsoft.accessflow.notifications.internal.strategy.SlackDirectMessageSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationDispatcherTest {

    private NotificationContextBuilder contextBuilder;
    private NotificationChannelRepository channelRepository;
    private UserNotificationService userNotificationService;
    private NotificationChannelStrategy emailStrategy;
    private NotificationChannelStrategy webhookStrategy;
    private SystemEmailFallback systemEmailFallback;
    private NotificationDigestQueue digestQueue;
    private SlackDirectMessageSender slackDirectMessageSender;
    private NotificationDispatcher dispatcher;
    /** Empty unless a test stores something, so every other test shows what a user without settings gets. */
    private final Map<UUID, EffectiveNotificationPreferences> storedPreferences = new HashMap<>();
    private final NotificationDeliveryPlanner deliveryPlanner =
            NotificationPreferenceFixtures.planner(storedPreferences);
    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID queryRequestId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        contextBuilder = mock(NotificationContextBuilder.class);
        channelRepository = mock(NotificationChannelRepository.class);
        userNotificationService = mock(UserNotificationService.class);
        emailStrategy = mock(NotificationChannelStrategy.class);
        when(emailStrategy.supports()).thenReturn(NotificationChannelType.EMAIL);
        webhookStrategy = mock(NotificationChannelStrategy.class);
        when(webhookStrategy.supports()).thenReturn(NotificationChannelType.WEBHOOK);
        systemEmailFallback = mock(SystemEmailFallback.class);
        digestQueue = mock(NotificationDigestQueue.class);
        slackDirectMessageSender = mock(SlackDirectMessageSender.class);
        dispatcher = new NotificationDispatcher(contextBuilder, channelRepository,
                userNotificationService, new ObjectMapper(), systemEmailFallback, deliveryPlanner, digestQueue,
                slackDirectMessageSender, Clock.systemUTC(), List.of(emailStrategy, webhookStrategy));
    }

    @Test
    void unknownQueryShortCircuits() {
        when(contextBuilder.build(any(), any(), any(), any(), any())).thenReturn(Optional.empty());

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
        verify(emailStrategy, never()).deliver(any(), any());
    }

    @Test
    void noChannelsConfiguredSkips() {
        whenContextBuilds();
        when(contextBuilder.lookupPlanChannelIds(datasourceId)).thenReturn(List.of());

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
        verify(emailStrategy, never()).deliver(any(), any());
    }

    @Test
    void planChannelsRoutedToMatchingStrategies() {
        whenContextBuilds();
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId(), webhookCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh, webhookCh));

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(webhookStrategy).deliver(any(), eq(webhookCh));
    }

    @Test
    void aiHighRiskUsesAllActiveChannelsForOrg() {
        whenContextBuilds();
        var slackCh = channel(NotificationChannelType.SLACK);
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(slackCh, emailCh));

        dispatcher.dispatch(NotificationEventType.AI_HIGH_RISK, queryRequestId, null, null, null);

        // Slack strategy isn't registered in this test so it's skipped silently.
        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
    }

    @Test
    void weeklyDigestReachesOnlyEmailChannelsNeverSharedChatOrWebhooks() {
        var slackStrategy = mock(NotificationChannelStrategy.class);
        when(slackStrategy.supports()).thenReturn(NotificationChannelType.SLACK);
        var withSlack = new NotificationDispatcher(contextBuilder, channelRepository,
                userNotificationService, new ObjectMapper(), systemEmailFallback, deliveryPlanner, digestQueue,
                slackDirectMessageSender, Clock.systemUTC(), List.of(emailStrategy, webhookStrategy, slackStrategy));
        var owner = UUID.randomUUID();
        var event = digestEvent(owner);
        when(contextBuilder.buildWeeklyDigest(event)).thenReturn(Optional.of(digestContext(owner)));
        var emailCh = channel(NotificationChannelType.EMAIL);
        var slackCh = channel(NotificationChannelType.SLACK);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(emailCh, slackCh, webhookCh));

        withSlack.dispatchWeeklyDigest(event);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(slackStrategy, never()).deliver(any(), any());
        verify(webhookStrategy, never()).deliver(any(), any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.WEEKLY_DIGEST),
                eq(Set.of(owner)), eq(orgId), any(), isNull(), isNull(), isNull(), any());
    }

    @Test
    void weeklyDigestFallsBackToSystemSmtpWhenOrgHasOnlySharedChannels() {
        var owner = UUID.randomUUID();
        var event = digestEvent(owner);
        when(contextBuilder.buildWeeklyDigest(event)).thenReturn(Optional.of(digestContext(owner)));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(channel(NotificationChannelType.WEBHOOK)));

        dispatcher.dispatchWeeklyDigest(event);

        verify(webhookStrategy, never()).deliver(any(), any());
        verify(systemEmailFallback).deliverIfPossible(any());
    }

    @Test
    void weeklyDigestForUnknownUserShortCircuits() {
        var event = digestEvent(UUID.randomUUID());
        when(contextBuilder.buildWeeklyDigest(event)).thenReturn(Optional.empty());

        dispatcher.dispatchWeeklyDigest(event);

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
    }

    /**
     * Where no email goes out, the inbox row is the only copy of the digest its owner gets, so
     * the row carries the four counts and the bell prints them.
     */
    @Test
    void weeklyDigestInboxRowCarriesTheDigestCounts() {
        var owner = UUID.randomUUID();
        var event = digestEvent(owner);
        when(contextBuilder.buildWeeklyDigest(event)).thenReturn(Optional.of(digestContext(owner)));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchWeeklyDigest(event);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.WEEKLY_DIGEST),
                eq(Set.of(owner)), eq(orgId), isNull(), isNull(), isNull(), isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"total_queries\":12")
                .contains("\"pending_approvals\":2")
                .contains("\"open_anomalies\":1")
                .contains("\"open_suggestions\":3")
                .doesNotContain("\"campaign\"");
    }

    /**
     * A campaign is not query-backed: it fans out to every active channel of the organization, and
     * its inbox row has no target id — the name and the deadline in the payload are all the bell
     * has to say which campaign opened.
     */
    @Test
    void attestationCampaignUsesAllActiveOrgChannelsAndNamesTheCampaignInThePayload() {
        var reviewer = UUID.randomUUID();
        var campaignId = UUID.randomUUID();
        when(contextBuilder.buildAttestationCampaign(campaignId, orgId)).thenReturn(Optional.of(
                attestationContext(campaignId, "Q4 access review",
                        Instant.parse("2027-01-15T09:30:00Z"),
                        List.of(new RecipientView(reviewer, "reviewer@x", "Reviewer")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(emailCh));

        dispatcher.dispatchAttestationCampaignOpened(campaignId, orgId);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(contextBuilder, never()).lookupPlanChannelIds(any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ATTESTATION_CAMPAIGN_OPENED), eq(Set.of(reviewer)),
                eq(orgId), isNull(), isNull(), isNull(), isNull(), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"campaign\":\"Q4 access review\"")
                .contains("\"due_at\":\"2027-01-15T09:30:00Z\"")
                .doesNotContain("total_queries");
    }

    @Test
    void attestationCampaignWithoutANameOrDeadlineOmitsBothKeys() {
        var reviewer = UUID.randomUUID();
        var campaignId = UUID.randomUUID();
        when(contextBuilder.buildAttestationCampaign(campaignId, orgId)).thenReturn(Optional.of(
                attestationContext(campaignId, null, null,
                        List.of(new RecipientView(reviewer, "reviewer@x", "Reviewer")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchAttestationCampaignOpened(campaignId, orgId);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ATTESTATION_CAMPAIGN_OPENED), eq(Set.of(reviewer)),
                eq(orgId), isNull(), isNull(), isNull(), isNull(), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).isEqualTo("{}");
    }

    @Test
    void attestationCampaignForAnUnknownCampaignShortCircuits() {
        var campaignId = UUID.randomUUID();
        when(contextBuilder.buildAttestationCampaign(campaignId, orgId)).thenReturn(Optional.empty());

        dispatcher.dispatchAttestationCampaignOpened(campaignId, orgId);

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    /**
     * Break-glass fans out like {@code AI_HIGH_RISK}: every active channel of the organization,
     * and an inbox row on the query that names who used the emergency path and where — the three
     * things the bell prints.
     */
    @Test
    void breakGlassUsesAllActiveOrgChannelsAndNamesTheSubmitterAndDatasourceInThePayload() {
        var admin = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.BREAK_GLASS_EXECUTED,
                        List.of(new RecipientView(admin, "admin@x", "Admin")))));
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(webhookCh));

        dispatcher.dispatch(NotificationEventType.BREAK_GLASS_EXECUTED, queryRequestId, null, null,
                null);

        verify(webhookStrategy).deliver(any(), eq(webhookCh));
        verify(contextBuilder, never()).lookupPlanChannelIds(any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.BREAK_GLASS_EXECUTED), eq(Set.of(admin)), eq(orgId),
                eq(queryRequestId), isNull(), isNull(), isNull(), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"query_id\":\"" + queryRequestId + "\"")
                .contains("\"datasource\":\"ds\"")
                .contains("\"submitter\":\"submit@example.com\"")
                .contains("\"submitter_name\":\"Sub\"");
    }

    /**
     * An approved erasure is the submitter's own notice: an inbox row that names the datasource,
     * and nothing on a channel. The datasource's review plan and the organization both have live
     * channels here, so either routing would show up as a delivery.
     */
    @Test
    void approvedErasureIsRecordedForTheSubmitterAndReachesNoChannel() {
        var submitter = UUID.randomUUID();
        var event = erasureApproved(submitter);
        when(contextBuilder.buildLifecycleErasure(event))
                .thenReturn(Optional.of(erasureContext(submitter, "orders-prod")));
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId(), webhookCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh, webhookCh));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(emailCh, webhookCh));

        dispatcher.dispatchErasureApproved(event);

        verify(emailStrategy, never()).deliver(any(), any());
        verify(webhookStrategy, never()).deliver(any(), any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.ERASURE_APPROVED),
                eq(Set.of(submitter)), eq(orgId), isNull(), isNull(), isNull(), isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).isEqualTo("{\"datasource\":\"orders-prod\"}");
    }

    @Test
    void approvedErasureWithNoDatasourceNameRecordsAnEmptyPayload() {
        var submitter = UUID.randomUUID();
        var event = erasureApproved(submitter);
        when(contextBuilder.buildLifecycleErasure(event))
                .thenReturn(Optional.of(erasureContext(submitter, null)));

        dispatcher.dispatchErasureApproved(event);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.ERASURE_APPROVED),
                eq(Set.of(submitter)), eq(orgId), isNull(), isNull(), isNull(), isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).isEqualTo("{}");
    }

    @Test
    void approvedErasureForAnUnknownSubmitterShortCircuits() {
        var event = erasureApproved(UUID.randomUUID());
        when(contextBuilder.buildLifecycleErasure(event)).thenReturn(Optional.empty());

        dispatcher.dispatchErasureApproved(event);

        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
        verify(emailStrategy, never()).deliver(any(), any());
    }

    /**
     * An event with no rule in {@code resolveChannels} and no datasource has no review plan to
     * read channels from. The lookup is never asked for a null id: it would throw.
     */
    @Test
    void aContextWithNoDatasourceAndNoChannelRuleKeepsItsInboxRowAndReachesNoChannel() {
        var recipient = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(new NotificationContext(
                        NotificationEventType.QUERY_APPROVED,
                        orgId,
                        queryRequestId, null, null, null, null, null, null, null,
                        null, null,
                        null, null, null, null, null, null, null, null,
                        List.of(new RecipientView(recipient, "user@x", "User")),
                        Instant.now(), "en", null)));

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(contextBuilder, never()).lookupPlanChannelIds(any());
        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
        verify(emailStrategy, never()).deliver(any(), any());
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.QUERY_APPROVED),
                eq(Set.of(recipient)), eq(orgId), eq(queryRequestId), isNull(), isNull(), isNull(),
                any());
    }

    private ErasureRequestApprovedEvent erasureApproved(UUID submitter) {
        return new ErasureRequestApprovedEvent(UUID.randomUUID(), orgId, UUID.randomUUID(),
                submitter, datasourceId);
    }

    /** Shaped like {@code NotificationContextBuilder.buildLifecycleErasure}: a datasource, no query. */
    private NotificationContext erasureContext(UUID submitter, String datasourceName) {
        return new NotificationContext(
                NotificationEventType.ERASURE_APPROVED,
                orgId,
                null, null, null, null, null, null, null, null,
                datasourceId, datasourceName,
                null, null, null, null, null, null, null, null,
                List.of(new RecipientView(submitter, "submitter@x", "Submitter")),
                Instant.now(), "en", null);
    }

    /** Shaped like {@code NotificationContextBuilder.buildAttestationCampaign}: no query, no user. */
    private NotificationContext attestationContext(UUID campaignId, String name, Instant dueAt,
                                                   List<RecipientView> recipients) {
        return new NotificationContext(
                NotificationEventType.ATTESTATION_CAMPAIGN_OPENED,
                orgId,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                URI.create("https://app.example.test/reviews/attestations"),
                recipients,
                Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                campaignId, name, dueAt,
                null);
    }

    /** Shaped like {@code NotificationContextBuilder.buildWeeklyDigest}: no query, no datasource. */
    private NotificationContext digestContext(UUID owner) {
        return new NotificationContext(
                NotificationEventType.WEEKLY_DIGEST,
                orgId,
                null, null, null, null, null, null, null, null, null, null,
                owner, "owner@example.com", "Owner",
                null, null, null, null,
                URI.create("https://app.example.test/dashboard"),
                List.of(new RecipientView(owner, "owner@example.com", "Owner")),
                Instant.now(), "en", null,
                null, null, null, null, null, null,
                new WeeklyDigestData(java.time.LocalDate.of(2026, 12, 7),
                        java.time.LocalDate.of(2026, 12, 13), 12, 2, 1, 3),
                null, null, null,
                null);
    }

    private com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent digestEvent(UUID userId) {
        return new com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent(orgId, userId,
                java.time.LocalDate.of(2026, 12, 7), java.time.LocalDate.of(2026, 12, 13),
                12, 2, 1, 3);
    }

    @Test
    void perChannelExceptionDoesNotPoisonOthers() {
        whenContextBuilds();
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId(), webhookCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh, webhookCh));
        doThrow(new RuntimeException("boom")).when(emailStrategy).deliver(any(), any());

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(webhookStrategy).deliver(any(), eq(webhookCh));
    }

    @Test
    void unknownStrategyTypeIsSkipped() {
        // Build a dispatcher with NO registered strategies.
        var emptyDispatcher = new NotificationDispatcher(contextBuilder, channelRepository,
                userNotificationService, new ObjectMapper(), systemEmailFallback, deliveryPlanner, digestQueue,
                slackDirectMessageSender, Clock.systemUTC(), List.of());
        whenContextBuilds();
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh));

        emptyDispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(emailStrategy, never()).deliver(any(), any());
    }

    @Test
    void systemEmailFallbackInvokedWhenNoEmailChannel() {
        var reviewer = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.QUERY_APPROVED,
                        List.of(new RecipientView(reviewer, "a@example.com", "A")))));
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(webhookCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(webhookCh));

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(systemEmailFallback).deliverIfPossible(any());
        verify(emailStrategy, never()).deliver(any(), any());
    }

    @Test
    void systemEmailFallbackSkippedWhenEmailChannelDelivers() {
        var reviewer = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.QUERY_APPROVED,
                        List.of(new RecipientView(reviewer, "a@example.com", "A")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh));

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(systemEmailFallback, never()).deliverIfPossible(any());
    }

    @Test
    void systemEmailFallbackSkippedWhenEventHasNoTemplate() {
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.TEST,
                        List.of(new RecipientView(UUID.randomUUID(), "a@example.com", "A")))));
        when(contextBuilder.lookupPlanChannelIds(datasourceId)).thenReturn(List.of());

        dispatcher.dispatch(NotificationEventType.TEST, queryRequestId, null, null, null);

        verify(systemEmailFallback, never()).deliverIfPossible(any());
    }

    @Test
    void persistsInAppNotificationsForReviewers() {
        var reviewerA = UUID.randomUUID();
        var reviewerB = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.QUERY_SUBMITTED,
                        List.of(new RecipientView(reviewerA, "a@x", "A"),
                                new RecipientView(reviewerB, "b@x", "B")))));
        when(contextBuilder.lookupPlanChannelIds(datasourceId)).thenReturn(List.of());

        dispatcher.dispatch(NotificationEventType.QUERY_SUBMITTED, queryRequestId, null, null, null);

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.QUERY_SUBMITTED),
                eq(Set.of(reviewerA, reviewerB)),
                eq(orgId),
                eq(queryRequestId),
                isNull(),
                isNull(),
                isNull(),
                any());
    }

    @Test
    void persistsApiRequestNotificationWithApiRequestId() {
        var reviewer = UUID.randomUUID();
        var apiRequestId = UUID.randomUUID();
        when(contextBuilder.buildApiRequest(
                eq(NotificationEventType.API_REQUEST_SUBMITTED), eq(apiRequestId)))
                .thenReturn(Optional.of(sampleApiContext(apiRequestId,
                        List.of(new RecipientView(reviewer, "a@x", "A")))));
        when(contextBuilder.lookupPlanChannelIds(any())).thenReturn(List.of());

        dispatcher.dispatchApiRequest(NotificationEventType.API_REQUEST_SUBMITTED, apiRequestId);

        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.API_REQUEST_SUBMITTED),
                eq(Set.of(reviewer)),
                eq(orgId),
                isNull(),
                eq(apiRequestId),
                isNull(),
                isNull(),
                any());
    }

    @Test
    void persistsDeploymentNotificationWithDeploymentRequestIdAndPayload() {
        var reviewer = UUID.randomUUID();
        var deploymentRequestId = UUID.randomUUID();
        when(contextBuilder.buildDeployment(
                eq(NotificationEventType.DEPLOYMENT_OUTCOME_FAILED), eq(deploymentRequestId),
                eq(com.bablsoft.accessflow.deploygov.api.DeploymentOutcome.ROLLED_BACK), isNull()))
                .thenReturn(Optional.of(sampleDeploymentContext(
                        NotificationEventType.DEPLOYMENT_OUTCOME_FAILED, deploymentRequestId,
                        com.bablsoft.accessflow.deploygov.api.DeploymentOutcome.ROLLED_BACK,
                        List.of(new RecipientView(reviewer, "a@x", "A")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_OUTCOME_FAILED,
                deploymentRequestId,
                com.bablsoft.accessflow.deploygov.api.DeploymentOutcome.ROLLED_BACK, null);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.DEPLOYMENT_OUTCOME_FAILED),
                eq(Set.of(reviewer)),
                eq(orgId),
                isNull(),
                isNull(),
                eq(deploymentRequestId),
                isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"deployment_id\":\"" + deploymentRequestId + "\"")
                .contains("\"environment\":\"production\"")
                .contains("\"version\":\"2.4.1\"")
                .contains("\"outcome\":\"ROLLED_BACK\"")
                .contains("\"datasource\":\"payments-pipeline\"");
    }

    @Test
    void verificationFailedPayloadCarriesTheBreachDetailForTheBell() {
        var reviewer = UUID.randomUUID();
        var deploymentRequestId = UUID.randomUUID();
        var base = sampleDeploymentContext(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                deploymentRequestId, null, List.of(new RecipientView(reviewer, "a@x", "A")));
        var ctx = org.mockito.Mockito.spy(base);
        org.mockito.Mockito.doReturn("health: 3/3 failed samples").when(ctx).deploymentDecisionReason();
        when(contextBuilder.buildDeployment(
                eq(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED), eq(deploymentRequestId),
                isNull(), eq("health: 3/3 failed samples")))
                .thenReturn(Optional.of(ctx));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                deploymentRequestId, null, "health: 3/3 failed samples");

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED), eq(Set.of(reviewer)),
                eq(orgId), isNull(), isNull(), eq(deploymentRequestId), isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"verification_detail\":\"health: 3/3 failed samples\"");
    }

    /**
     * #695: deployment pipelines carry no review-plan channel binding, so every deployment event
     * must fan out org-wide. Falling through to the plan-channel lookup would silently deliver to
     * zero channels (null datasource → empty plan list).
     */
    @Test
    void deploymentEventsUseAllActiveChannelsForOrg() {
        var deploymentRequestId = UUID.randomUUID();
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(emailCh));
        for (var eventType : List.of(NotificationEventType.DEPLOYMENT_SUBMITTED,
                NotificationEventType.DEPLOYMENT_APPROVED,
                NotificationEventType.DEPLOYMENT_REJECTED,
                NotificationEventType.DEPLOYMENT_OUTCOME_FAILED,
                NotificationEventType.DEPLOYMENT_BREAK_GLASS_EXECUTED,
                NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                // #985: the shared reminder types, on a deployment context.
                NotificationEventType.REVIEW_ESCALATED,
                NotificationEventType.REVIEW_NUDGE)) {
            when(contextBuilder.buildDeployment(eq(eventType), eq(deploymentRequestId), any(),
                    any()))
                    .thenReturn(Optional.of(sampleDeploymentContext(eventType, deploymentRequestId,
                            null, List.of(new RecipientView(UUID.randomUUID(), "a@x", "A")))));

            dispatcher.dispatchDeployment(eventType, deploymentRequestId, null, null);
        }
        verify(emailStrategy, org.mockito.Mockito.times(8)).deliver(any(), eq(emailCh));
        verify(contextBuilder, never()).lookupPlanChannelIds(any());
    }

    @Test
    void persistsSchemaChangeNotificationAgainstItsPromotionWithPayload() {
        var promoter = UUID.randomUUID();
        var promotionId = UUID.randomUUID();
        when(contextBuilder.buildSchemaChangePromotion(
                NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, promotionId))
                .thenReturn(Optional.of(sampleSchemaChangeContext(
                        NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED, promotionId, null,
                        List.of(new RecipientView(promoter, "p@x", "P")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchSchemaChangePromotion(NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED,
                promotionId);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED),
                eq(Set.of(promoter)),
                eq(orgId),
                isNull(),
                isNull(),
                isNull(),
                eq(promotionId),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"schema_change_promotion_id\":\"" + promotionId + "\"")
                .contains("\"change_set\":\"add-invoice-index\"")
                .contains("\"environment\":\"staging\"")
                .contains("\"promotion_status\":\"PARTIALLY_APPLIED\"")
                .contains("\"datasource\":\"billing-pipeline\"");
    }

    @Test
    void persistsDriftNotificationWithNoTargetAndTheNewFindingCount() {
        var manager = UUID.randomUUID();
        var event = new com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent(UUID.randomUUID(),
                orgId, UUID.randomUUID(), UUID.randomUUID(), 4);
        when(contextBuilder.buildSchemaDrift(event)).thenReturn(Optional.of(sampleSchemaChangeContext(
                NotificationEventType.SCHEMA_DRIFT_DETECTED, null, 4,
                List.of(new RecipientView(manager, "m@x", "M")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchSchemaDrift(event);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.SCHEMA_DRIFT_DETECTED),
                eq(Set.of(manager)),
                eq(orgId),
                isNull(),
                isNull(),
                isNull(),
                isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).contains("\"new_finding_count\":4")
                .doesNotContain("schema_change_promotion_id");
    }

    /** #882: schema-change events carry the pipeline in datasourceId — a plan lookup would find nothing. */
    @Test
    void schemaChangeEventsUseAllActiveChannelsForOrg() {
        var promotionId = UUID.randomUUID();
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of(emailCh));
        for (var eventType : List.of(NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED,
                NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED,
                NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED)) {
            when(contextBuilder.buildSchemaChangePromotion(eventType, promotionId))
                    .thenReturn(Optional.of(sampleSchemaChangeContext(eventType, promotionId, null,
                            List.of(new RecipientView(UUID.randomUUID(), "a@x", "A")))));
            dispatcher.dispatchSchemaChangePromotion(eventType, promotionId);
        }
        var event = new com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent(UUID.randomUUID(),
                orgId, UUID.randomUUID(), UUID.randomUUID(), 1);
        when(contextBuilder.buildSchemaDrift(event)).thenReturn(Optional.of(sampleSchemaChangeContext(
                NotificationEventType.SCHEMA_DRIFT_DETECTED, null, 1,
                List.of(new RecipientView(UUID.randomUUID(), "a@x", "A")))));
        dispatcher.dispatchSchemaDrift(event);

        verify(emailStrategy, org.mockito.Mockito.times(4)).deliver(any(), eq(emailCh));
        verify(contextBuilder, never()).lookupPlanChannelIds(any());
    }

    @Test
    void unknownSchemaChangeTargetsShortCircuit() {
        when(contextBuilder.buildSchemaChangePromotion(any(), any())).thenReturn(Optional.empty());
        when(contextBuilder.buildSchemaDrift(any())).thenReturn(Optional.empty());

        dispatcher.dispatchSchemaChangePromotion(NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED,
                UUID.randomUUID());
        dispatcher.dispatchSchemaDrift(new com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent(
                UUID.randomUUID(), orgId, UUID.randomUUID(), UUID.randomUUID(), 1));

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    /** #942: budgets are per user, not per plan — both events fan out org-wide and record in-app. */
    @Test
    void dataBudgetEventsUseAllActiveChannelsAndCarryTheDatasourceInThePayload() {
        var userId = UUID.randomUUID();
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of(emailCh));
        for (var exhausted : List.of(false, true)) {
            var event = new com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent(orgId, userId,
                    datasourceId, UUID.randomUUID(), "daily-reads", exhausted, 80, exhausted ? 100 : 85,
                    1000L, null, 850L, 0L, 60,
                    com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW);
            var type = exhausted ? NotificationEventType.DATA_BUDGET_EXHAUSTED
                    : NotificationEventType.DATA_BUDGET_THRESHOLD_REACHED;
            when(contextBuilder.buildDataBudget(event)).thenReturn(Optional.of(sampleDataBudgetContext(type,
                    userId, List.of(new RecipientView(userId, "u@x", "U")))));
            dispatcher.dispatchDataBudget(event);
        }

        verify(emailStrategy, org.mockito.Mockito.times(2)).deliver(any(), eq(emailCh));
        verify(contextBuilder, never()).lookupPlanChannelIds(any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.DATA_BUDGET_EXHAUSTED),
                eq(Set.of(userId)),
                eq(orgId),
                isNull(),
                isNull(),
                isNull(),
                isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"datasource_id\":\"" + datasourceId + "\"")
                .contains("\"datasource\":\"warehouse\"")
                .contains("\"budget\":\"daily-reads\"")
                .contains("\"used_percent\":100");
    }

    @Test
    void dataBudgetWithNoRecipientShortCircuits() {
        when(contextBuilder.buildDataBudget(any())).thenReturn(Optional.empty());

        dispatcher.dispatchDataBudget(new com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent(
                orgId, UUID.randomUUID(), datasourceId, UUID.randomUUID(), "b", false, 80, 80, 10L, null,
                8L, 0L, 60, com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT));

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void unknownDeploymentRequestShortCircuits() {
        when(contextBuilder.buildDeployment(any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        dispatcher.dispatchDeployment(NotificationEventType.DEPLOYMENT_APPROVED,
                UUID.randomUUID(), null, null);

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void skipsTestEventForInAppPersistence() {
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.TEST,
                        List.of(new RecipientView(UUID.randomUUID(), "x@x", "X")))));
        when(contextBuilder.lookupPlanChannelIds(datasourceId)).thenReturn(List.of());

        dispatcher.dispatch(NotificationEventType.TEST, queryRequestId, null, null, null);

        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void persistenceFailureIsSwallowed() {
        var reviewer = UUID.randomUUID();
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.QUERY_APPROVED,
                        List.of(new RecipientView(reviewer, "a@x", "A")))));
        doThrow(new RuntimeException("db down"))
                .when(userNotificationService).recordForUsers(any(), any(), any(), any(), any(), any(), any(), any());
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(contextBuilder.lookupPlanChannelIds(datasourceId)).thenReturn(List.of(emailCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh));

        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        // Channels still receive the event even though in-app persistence failed.
        verify(emailStrategy).deliver(any(), eq(emailCh));
    }

    private void whenContextBuilds() {
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(sampleContext()));
    }

    @Test
    void dispatchQueryExecutedRoutesViaPlanChannelsAndPersistsOutcome() {
        var submitter = UUID.randomUUID();
        when(contextBuilder.buildQueryExecuted(queryRequestId, QueryStatus.EXECUTED, 5L, 120L))
                .thenReturn(Optional.of(sampleExecutedContext(
                        List.of(new RecipientView(submitter, "a@x", "A")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh));

        dispatcher.dispatchQueryExecuted(queryRequestId, QueryStatus.EXECUTED, 5L, 120L);

        // Plan channels, not the org-wide list — QUERY_EXECUTED is submitter-targeted.
        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.QUERY_EXECUTED),
                eq(Set.of(submitter)),
                eq(orgId),
                eq(queryRequestId),
                isNull(),
                isNull(),
                isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"final_status\":\"EXECUTED\"")
                .contains("\"rows_affected\":5");
    }

    /**
     * An anomaly is not query-backed, so there is no review plan to route by: it fans out to every
     * active channel of the organization, and each recipient gets an in-app row with no target id.
     */
    @Test
    void dispatchAnomalyRecordsInAppAndUsesAllActiveOrgChannels() {
        var admin = UUID.randomUUID();
        var anomalyId = UUID.randomUUID();
        when(contextBuilder.buildAnomaly(anomalyId, orgId)).thenReturn(Optional.of(
                anomalyContext(anomalyId, List.of(new RecipientView(admin, "admin@x", "Admin")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId))
                .thenReturn(List.of(emailCh, webhookCh));

        dispatcher.dispatchAnomaly(anomalyId, orgId);

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(webhookStrategy).deliver(any(), eq(webhookCh));
        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.ANOMALY_DETECTED),
                eq(Set.of(admin)),
                eq(orgId),
                isNull(),
                isNull(),
                isNull(),
                isNull(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"datasource\":\"orders-prod\"")
                .contains("\"submitter\":\"alice@example.com\"");
    }

    @Test
    void dispatchAnomalyForAnUnknownAnomalyShortCircuits() {
        var anomalyId = UUID.randomUUID();
        when(contextBuilder.buildAnomaly(anomalyId, orgId)).thenReturn(Optional.empty());

        dispatcher.dispatchAnomaly(anomalyId, orgId);

        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(emailStrategy, never()).deliver(any(), any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    private NotificationContext anomalyContext(UUID anomalyId, List<RecipientView> recipients) {
        return new NotificationContext(
                NotificationEventType.ANOMALY_DETECTED,
                orgId,
                null, null, null, null, null, null, null,
                null,
                datasourceId, "orders-prod",
                UUID.randomUUID(), "alice@example.com", "Alice",
                null, null, null, null,
                URI.create("https://app.example.test/admin/anomalies"),
                recipients,
                Instant.now(), "en", null,
                anomalyId, "query_count", 4.2, 200.0, 5.0, "Alice",
                null,
                null, null, null,
                null);
    }

    @Test
    void dispatchQueryExecutedUnknownQueryShortCircuits() {
        when(contextBuilder.buildQueryExecuted(any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        dispatcher.dispatchQueryExecuted(queryRequestId, QueryStatus.EXECUTED, 5L, 120L);

        verify(emailStrategy, never()).deliver(any(), any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(), any(), any(), any());
    }

    /**
     * #895: connectors carry no review-plan channel binding, so every connector event fans out
     * org-wide, and the in-app payload carries the connector id (the bell routes on it) plus the
     * event detail under its own key rather than reviewer_comment.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = NotificationEventType.class,
            names = {"API_CONNECTOR_OAUTH2_TOKEN_FAILED", "API_CONNECTOR_DRIFT", "API_CONNECTOR_UNHEALTHY",
                    "API_CONNECTOR_BUDGET_EXCEEDED", "API_CONNECTOR_SECRET_STALE"})
    void dispatchApiConnectorUsesAllActiveOrgChannelsAndCarriesConnectorPayload(NotificationEventType type) {
        var connectorId = UUID.randomUUID();
        var admin = UUID.randomUUID();
        when(contextBuilder.buildApiConnector(type, connectorId, "detail-text", null))
                .thenReturn(Optional.of(connectorContext(type, connectorId, "detail-text",
                        List.of(new RecipientView(admin, "admin@x", "Admin")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of(emailCh));

        dispatcher.dispatchApiConnector(type, connectorId, "detail-text");

        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(channelRepository, never())
                .findAllByOrganizationIdAndIdInAndActiveTrue(any(), any());
        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(eq(type), eq(Set.of(admin)), eq(orgId),
                isNull(), isNull(), isNull(), isNull(), payloadCaptor.capture());
        assertThat(payloadCaptor.getValue())
                .contains("\"connector_id\":\"" + connectorId + "\"")
                .contains("\"detail\":\"detail-text\"")
                .contains("\"datasource\":\"Stripe\"")
                .doesNotContain("reviewer_comment");
    }

    @Test
    void dispatchApiConnectorWithoutDetailOmitsTheKey() {
        var connectorId = UUID.randomUUID();
        var admin = UUID.randomUUID();
        when(contextBuilder.buildApiConnector(NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED,
                connectorId, null, null))
                .thenReturn(Optional.of(connectorContext(NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED,
                        connectorId, null, List.of(new RecipientView(admin, "admin@x", "Admin")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED, connectorId, null);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(any(), any(), any(), any(), any(), any(), any(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).contains("\"connector_id\"").doesNotContain("\"detail\"")
                .doesNotContain("auto_accepted");
    }

    @Test
    void anAutoAcceptedDriftCarriesTheFlagInTheInAppPayload() {
        var connectorId = UUID.randomUUID();
        var admin = UUID.randomUUID();
        when(contextBuilder.buildApiConnector(NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "2", true))
                .thenReturn(Optional.of(autoAcceptedDriftContext(connectorId,
                        List.of(new RecipientView(admin, "admin@x", "Admin")))));
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(orgId)).thenReturn(List.of());

        dispatcher.dispatchApiConnector(NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "2", true);

        var payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(userNotificationService).recordForUsers(any(), any(), any(), any(), any(), any(), any(),
                payloadCaptor.capture());
        assertThat(payloadCaptor.getValue()).contains("\"auto_accepted\":true");
    }

    private NotificationContext autoAcceptedDriftContext(UUID connectorId, List<RecipientView> recipients) {
        var base = connectorContext(NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "2", recipients);
        return new NotificationContext(base.eventType(), base.organizationId(),
                null, null, null, null, null, null, null, null,
                connectorId, base.datasourceName(),
                null, null, null, null, null, null,
                base.reviewerComment(), base.reviewUrl(), recipients, base.occurredAt(), base.locale(),
                null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null,
                null, null,
                true,
                false);
    }

    @Test
    void dispatchApiConnectorUnknownShortCircuits() {
        var connectorId = UUID.randomUUID();
        when(contextBuilder.buildApiConnector(any(), eq(connectorId), any(), any())).thenReturn(Optional.empty());

        dispatcher.dispatchApiConnector(
                NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "1");

        verify(emailStrategy, never()).deliver(any(), any());
    }

    private NotificationContext connectorContext(NotificationEventType type, UUID connectorId, String detail,
                                                 List<RecipientView> recipients) {
        return new NotificationContext(
                type, orgId,
                null, null, null, null, null, null, null, null,
                connectorId, "Stripe",
                null, null, null, null, null, null,
                detail,
                URI.create("https://af.example/api-connectors/" + connectorId + "/settings"),
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null);
    }

    private NotificationContext sampleContextWithRecipients(NotificationEventType type,
                                                            List<RecipientView> recipients) {
        return new NotificationContext(
                type,
                orgId, queryRequestId, QueryType.SELECT,
                "SELECT 1", "SELECT 1", "SELECT 1",
                RiskLevel.LOW, 10, "ok",
                datasourceId, "ds",
                UUID.randomUUID(), "submit@example.com", "Sub",
                null, null, null, null,
                URI.create("https://app.example.test/queries/x"),
                recipients, Instant.now(), "en", null);
    }

    /** A QUERY_EXECUTED context (#627) carrying the execution outcome in the trailing fields. */
    private NotificationContext sampleDeploymentContext(
            NotificationEventType type, UUID deploymentRequestId,
            com.bablsoft.accessflow.deploygov.api.DeploymentOutcome outcome,
            List<RecipientView> recipients) {
        return new NotificationContext(
                type,
                orgId,
                null,
                null, null, null, null,
                null, null, null,
                UUID.randomUUID(), "payments-pipeline",
                UUID.randomUUID(), "submit@example.com", "Sub",
                null,
                null, null, null,
                null,
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                deploymentRequestId, "production", "2.4.1", outcome, null);
    }

    private NotificationContext sampleSchemaChangeContext(NotificationEventType type, UUID promotionId,
                                                          Integer newFindingCount,
                                                          List<RecipientView> recipients) {
        return new NotificationContext(
                type, orgId, null,
                null, null, null, null,
                null, null, null,
                UUID.randomUUID(), "billing-pipeline",
                null, null, null,
                null,
                null, null, null,
                null,
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                null, "staging", null, null, null,
                promotionId,
                promotionId == null ? null : "add-invoice-index",
                promotionId == null ? null : "PARTIALLY_APPLIED",
                null,
                newFindingCount);
    }

    private NotificationContext sampleDataBudgetContext(NotificationEventType type, UUID userId,
                                                        List<RecipientView> recipients) {
        var exhausted = type == NotificationEventType.DATA_BUDGET_EXHAUSTED;
        return new NotificationContext(
                type, orgId, null,
                null, null, null, null,
                null, null, null,
                datasourceId, "warehouse",
                userId, "u@x", "U",
                null,
                null, null, null,
                null,
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                null, null, null,
                null, null, null,
                null, null, null,
                null, null, null, null, null,
                null, null, null, null,
                null,
                new DataBudgetNotice(UUID.randomUUID(), "daily-reads", exhausted, 80, exhausted ? 100 : 85,
                        1000L, null, 850L, 0L, 60,
                        com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REQUIRE_REVIEW));
    }

    private NotificationContext sampleExecutedContext(List<RecipientView> recipients) {
        return new NotificationContext(
                NotificationEventType.QUERY_EXECUTED,
                orgId, queryRequestId, QueryType.SELECT,
                "SELECT 1", "SELECT 1", "SELECT 1",
                RiskLevel.LOW, 10, "ok",
                datasourceId, "ds",
                UUID.randomUUID(), "submit@example.com", "Sub",
                null, null, null, null,
                URI.create("https://app.example.test/queries/x"),
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                null,
                QueryStatus.EXECUTED, 5L, 120L);
    }

    private NotificationContext sampleApiContext(UUID apiRequestId, List<RecipientView> recipients) {
        return new NotificationContext(
                NotificationEventType.API_REQUEST_SUBMITTED,
                orgId, null, null,
                null, null, null,
                null, null, null,
                datasourceId, "conn",
                UUID.randomUUID(), "submit@example.com", "Sub",
                "GET /things", null, null, null,
                URI.create("https://app.example.test/api-requests/x"),
                recipients, Instant.now(), "en", null,
                null, null, null, null, null, null,
                null,
                null, null, null,
                apiRequestId);
    }

    private NotificationChannelEntity channel(NotificationChannelType type) {
        var c = new NotificationChannelEntity();
        c.setId(UUID.randomUUID());
        c.setOrganizationId(orgId);
        c.setChannelType(type);
        c.setName(type.name());
        c.setActive(true);
        c.setConfigJson("{}");
        c.setCreatedAt(Instant.now());
        return c;
    }

    private NotificationContext sampleContext() {
        return new NotificationContext(
                NotificationEventType.QUERY_APPROVED,
                orgId, queryRequestId, QueryType.SELECT,
                "SELECT 1", "SELECT 1", "SELECT 1",
                RiskLevel.LOW, 10, "ok",
                datasourceId, "ds",
                UUID.randomUUID(), "submit@example.com", "Sub",
                null, null, null, null,
                URI.create("https://app.example.test/queries/x"),
                List.of(), Instant.now(), "en", null);
    }

    @Test
    void dispatchStageAdvancedRoutesViaPlanChannelsAndRecordsTheInboxRow() {
        var approver = UUID.randomUUID();
        when(contextBuilder.buildStageAdvanced(queryRequestId, 1))
                .thenReturn(Optional.of(sampleContextWithRecipients(
                        NotificationEventType.REVIEW_STAGE_ADVANCED,
                        List.of(new RecipientView(approver, "two@x", "Two")))));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(List.of(emailCh.getId()));
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(emailCh));

        dispatcher.dispatchStageAdvanced(queryRequestId, 1);

        // The plan's channels, like the first review request — never the org-wide list.
        verify(emailStrategy).deliver(any(), eq(emailCh));
        verify(channelRepository, never()).findAllByOrganizationIdAndActiveTrue(any());
        verify(userNotificationService).recordForUsers(
                eq(NotificationEventType.REVIEW_STAGE_ADVANCED), eq(Set.of(approver)), eq(orgId),
                eq(queryRequestId), isNull(), isNull(), isNull(), any());
    }

    @Test
    void dispatchStageAdvancedShortCircuitsWhenThereIsNoContext() {
        when(contextBuilder.buildStageAdvanced(queryRequestId, 1)).thenReturn(Optional.empty());

        dispatcher.dispatchStageAdvanced(queryRequestId, 1);

        verify(emailStrategy, never()).deliver(any(), any());
        verify(userNotificationService, never()).recordForUsers(any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void aRecipientWithEmailOffIsLeftOutOfTheEmailWhileTheWebhookGetsTheWholeContext() {
        var muted = UUID.randomUUID();
        var other = UUID.randomUUID();
        store(muted, true, NotificationEmailMode.OFF);
        var ctx = approvedFor(muted, other);
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        planChannels(emailCh, webhookCh);

        dispatchApproved();

        verify(emailStrategy).deliver(
                ctx.withRecipients(List.of(NotificationPreferenceFixtures.recipient(other))), emailCh);
        verify(webhookStrategy).deliver(same(ctx), eq(webhookCh));
        verifyRecordedFor(Set.of(muted, other));
    }

    @Test
    void theSystemSmtpFallbackMailsOnlyWhoWantsTheEmail() {
        var muted = UUID.randomUUID();
        var other = UUID.randomUUID();
        store(muted, true, NotificationEmailMode.OFF);
        var ctx = approvedFor(muted, other);
        planChannels();

        dispatchApproved();

        verify(systemEmailFallback).deliverIfPossible(
                ctx.withRecipients(List.of(NotificationPreferenceFixtures.recipient(other))));
    }

    @Test
    void aRecipientWithTheBellOffGetsNoInboxRow() {
        var muted = UUID.randomUUID();
        var other = UUID.randomUUID();
        store(muted, false, NotificationEmailMode.IMMEDIATE);
        approvedFor(muted, other);
        planChannels();

        dispatchApproved();

        verifyRecordedFor(Set.of(other));
    }

    @Test
    void whereNobodyWantsTheEmailNeitherTheChannelNorTheFallbackIsUsed() {
        var muted = UUID.randomUUID();
        store(muted, true, NotificationEmailMode.OFF);
        var ctx = approvedFor(muted);
        var emailCh = channel(NotificationChannelType.EMAIL);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        planChannels(emailCh, webhookCh);

        dispatchApproved();

        verify(emailStrategy, never()).deliver(any(), any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
        verify(webhookStrategy).deliver(same(ctx), eq(webhookCh));
    }

    @Test
    void whereNobodyWantsTheEmailAndNoEmailChannelExistsTheFallbackIsNotUsedEither() {
        var muted = UUID.randomUUID();
        store(muted, true, NotificationEmailMode.OFF);
        approvedFor(muted);
        planChannels();

        dispatchApproved();

        verify(systemEmailFallback, never()).deliverIfPossible(any());
    }

    @Test
    void aHeldEmailIsQueuedAndNotSent() {
        var digested = UUID.randomUUID();
        var quiet = UUID.randomUUID();
        var other = UUID.randomUUID();
        store(digested, true, NotificationEmailMode.DAILY_DIGEST);
        storedPreferences.put(quiet, NotificationPreferenceFixtures.quietAtNoon());
        var ctx = approvedFor(digested, quiet, other);
        var emailCh = channel(NotificationChannelType.EMAIL);
        planChannels(emailCh);

        dispatchApprovedAtNoon();

        verify(digestQueue).enqueue(same(ctx), eq(List.of(
                new HeldEmail(NotificationPreferenceFixtures.recipient(digested),
                        Instant.parse("2027-01-01T08:00:00Z")),
                new HeldEmail(NotificationPreferenceFixtures.recipient(quiet),
                        Instant.parse("2026-12-31T13:00:00Z")))), eq(NotificationPreferenceFixtures.NOON));
        assertThat(emailedThrough(emailCh)).containsExactly(NotificationPreferenceFixtures.recipient(other));
        verifyRecordedFor(Set.of(digested, quiet, other));
    }

    @Test
    void whereEveryEmailIsHeldNothingIsSentAndSharedChannelsStillGetTheNotification() {
        var digested = UUID.randomUUID();
        store(digested, true, NotificationEmailMode.DAILY_DIGEST);
        var ctx = approvedFor(digested);
        var webhookCh = channel(NotificationChannelType.WEBHOOK);
        planChannels(channel(NotificationChannelType.EMAIL), webhookCh);

        dispatchApproved();

        verify(digestQueue).enqueue(same(ctx), any(), any());
        verify(emailStrategy, never()).deliver(any(), any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
        verify(webhookStrategy).deliver(same(ctx), eq(webhookCh));
    }

    @Test
    void theSystemSmtpServerIsReasonEnoughToQueue() {
        var digested = UUID.randomUUID();
        store(digested, true, NotificationEmailMode.DAILY_DIGEST);
        var ctx = approvedFor(digested);
        planChannels();
        when(systemEmailFallback.isConfigured(orgId)).thenReturn(true);

        dispatchApproved();

        verify(digestQueue).enqueue(same(ctx), any(), any());
        verify(systemEmailFallback, never()).deliverIfPossible(any());
    }

    @Test
    void nothingIsQueuedWhereNoEmailCouldBeSent() {
        var digested = UUID.randomUUID();
        store(digested, true, NotificationEmailMode.DAILY_DIGEST);
        approvedFor(digested);
        planChannels(channel(NotificationChannelType.WEBHOOK));

        dispatchApproved();

        verify(digestQueue, never()).enqueue(any(), any(), any());
    }

    @Test
    void anEventWithoutAnEmailIsNotQueued() {
        var requester = UUID.randomUUID();
        store(requester, true, NotificationEmailMode.DAILY_DIGEST);
        var ctx = NotificationPreferenceFixtures.context(NotificationEventType.ERASURE_APPROVED, false,
                List.of(NotificationPreferenceFixtures.recipient(requester)));
        when(contextBuilder.buildLifecycleErasure(any())).thenReturn(Optional.of(ctx));
        when(systemEmailFallback.isConfigured(any())).thenReturn(true);

        dispatcher.dispatchErasureApproved(mock(ErasureRequestApprovedEvent.class));

        verify(digestQueue, never()).enqueue(any(), any(), any());
    }

    @Test
    void aMandatoryNotificationIsSentAtOnceAndNeverQueued() {
        var admin = UUID.randomUUID();
        storedPreferences.put(admin, NotificationPreferenceFixtures.mutedAndQuiet());
        var ctx = NotificationPreferenceFixtures.context(NotificationEventType.AI_HIGH_RISK, false,
                List.of(NotificationPreferenceFixtures.recipient(admin)));
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(ctx));
        var emailCh = channel(NotificationChannelType.EMAIL);
        when(channelRepository.findAllByOrganizationIdAndActiveTrue(ctx.organizationId()))
                .thenReturn(List.of(emailCh));

        dispatcherAtNoon().dispatch(NotificationEventType.AI_HIGH_RISK, queryRequestId, null, null, null);

        verify(digestQueue, never()).enqueue(any(), any(), any());
        assertThat(emailedThrough(emailCh)).containsExactly(NotificationPreferenceFixtures.recipient(admin));
    }

    @Test
    void anEmailThatCannotBeQueuedIsSentAtOnce() {
        var digested = UUID.randomUUID();
        var other = UUID.randomUUID();
        store(digested, true, NotificationEmailMode.DAILY_DIGEST);
        var ctx = approvedFor(digested, other);
        var emailCh = channel(NotificationChannelType.EMAIL);
        planChannels(emailCh);
        doThrow(new IllegalStateException("database is down")).when(digestQueue).enqueue(any(), any(), any());

        dispatchApproved();

        assertThat(emailedThrough(emailCh)).containsExactlyInAnyOrderElementsOf(ctx.recipients());
    }

    @Test
    void slackDirectMessagesGoToExactlyWhoAskedAndTheSharedSlackChannelIsUntouched() {
        var slackStrategy = mock(NotificationChannelStrategy.class);
        when(slackStrategy.supports()).thenReturn(NotificationChannelType.SLACK);
        var withSlack = new NotificationDispatcher(contextBuilder, channelRepository,
                userNotificationService, new ObjectMapper(), systemEmailFallback, deliveryPlanner, digestQueue,
                slackDirectMessageSender, Clock.systemUTC(), List.of(slackStrategy));
        var asked = UUID.randomUUID();
        var other = UUID.randomUUID();
        storeSlackDm(asked);
        var ctx = approvedFor(asked, other);
        var slackCh = channel(NotificationChannelType.SLACK);
        planChannels(slackCh);

        withSlack.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);

        verify(slackDirectMessageSender).send(same(ctx), eq(Set.of(asked)));
        verify(slackStrategy).deliver(same(ctx), eq(slackCh));
    }

    @Test
    void withNoSettingsNobodyIsToBeSentASlackDirectMessage() {
        var ctx = approvedFor(UUID.randomUUID());
        planChannels();

        dispatchApproved();

        verify(slackDirectMessageSender).send(same(ctx), eq(Set.of()));
    }

    @Test
    void aFailingSlackDirectMessageStopsNoOtherDelivery() {
        var asked = UUID.randomUUID();
        storeSlackDm(asked);
        approvedFor(asked);
        planChannels();
        doThrow(new IllegalStateException("token does not decrypt")).when(slackDirectMessageSender)
                .send(any(), any());

        dispatchApproved();

        verifyRecordedFor(Set.of(asked));
        verify(systemEmailFallback).deliverIfPossible(any());
    }

    private void storeSlackDm(UUID userId) {
        storedPreferences.put(userId, NotificationPreferenceFixtures.with(NotificationPreferenceFixtures
                .choice(NotificationCategory.MY_REQUESTS, true, NotificationEmailMode.IMMEDIATE, true, true)));
    }

    private List<RecipientView> emailedThrough(NotificationChannelEntity channel) {
        var sent = ArgumentCaptor.forClass(NotificationContext.class);
        verify(emailStrategy).deliver(sent.capture(), eq(channel));
        return sent.getValue().recipients();
    }

    private NotificationDispatcher dispatcherAtNoon() {
        return new NotificationDispatcher(contextBuilder, channelRepository,
                userNotificationService, new ObjectMapper(), systemEmailFallback, deliveryPlanner, digestQueue,
                slackDirectMessageSender, Clock.fixed(NotificationPreferenceFixtures.NOON, ZoneOffset.UTC),
                List.of(emailStrategy));
    }

    private void dispatchApprovedAtNoon() {
        dispatcherAtNoon().dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);
    }

    private void store(UUID userId, boolean inApp, NotificationEmailMode emailMode) {
        storedPreferences.put(userId, NotificationPreferenceFixtures.with(NotificationPreferenceFixtures
                .choice(NotificationCategory.MY_REQUESTS, inApp, emailMode, true, false)));
    }

    private NotificationContext approvedFor(UUID... userIds) {
        var ctx = sampleContext().withRecipients(Arrays.stream(userIds)
                .map(NotificationPreferenceFixtures::recipient)
                .toList());
        when(contextBuilder.build(any(), eq(queryRequestId), any(), any(), any()))
                .thenReturn(Optional.of(ctx));
        return ctx;
    }

    private void planChannels(NotificationChannelEntity... channels) {
        when(contextBuilder.lookupPlanChannelIds(datasourceId))
                .thenReturn(Arrays.stream(channels).map(NotificationChannelEntity::getId).toList());
        when(channelRepository.findAllByOrganizationIdAndIdInAndActiveTrue(eq(orgId), anyCollection()))
                .thenReturn(List.of(channels));
    }

    private void dispatchApproved() {
        dispatcher.dispatch(NotificationEventType.QUERY_APPROVED, queryRequestId, null, null, null);
    }

    private void verifyRecordedFor(Set<UUID> userIds) {
        verify(userNotificationService).recordForUsers(eq(NotificationEventType.QUERY_APPROVED),
                eq(userIds), eq(orgId), eq(queryRequestId), isNull(), isNull(), isNull(), any());
    }
}
