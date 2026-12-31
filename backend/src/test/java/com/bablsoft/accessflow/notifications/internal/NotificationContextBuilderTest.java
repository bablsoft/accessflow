package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.ai.api.BehaviorAnomalyLookupService;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyStatus;
import com.bablsoft.accessflow.ai.api.BehaviorAnomalyView;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignLookupService;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignSummary;
import com.bablsoft.accessflow.core.api.AiAnalysisLookupService;
import com.bablsoft.accessflow.core.api.AiAnalysisSummaryView;
import com.bablsoft.accessflow.core.api.ApproverRule;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.LocalizationConfigView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.ReviewPlanLookupService;
import com.bablsoft.accessflow.core.api.ReviewDecisionSnapshot;
import com.bablsoft.accessflow.core.api.ReviewPlanSnapshot;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.dashboard.events.WeeklyDigestReadyEvent;
import com.bablsoft.accessflow.access.api.GrantUsageRecommendation;
import com.bablsoft.accessflow.access.events.GrantStaleEvent;
import com.bablsoft.accessflow.compliance.events.SensitiveResultExportedEvent;
import com.bablsoft.accessflow.core.api.DataClassification;
import com.bablsoft.accessflow.core.api.GrantResourceKind;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestApprovedEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.bablsoft.accessflow.notifications.internal.config.NotificationsProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class NotificationContextBuilderTest {

    private QueryRequestLookupService queryRequestLookup;
    private QueryRequestStateService queryRequestStateService;
    private ReviewPlanLookupService reviewPlanLookup;
    private AiAnalysisLookupService aiLookup;
    private DatasourceAdminService datasourceAdmin;
    private UserQueryService userQuery;
    private LocalizationConfigService localizationConfig;
    private BehaviorAnomalyLookupService behaviorAnomalyLookup;
    private AttestationCampaignLookupService attestationLookup;
    private com.bablsoft.accessflow.apigov.api.ApiRequestNotificationLookupService apiRequestLookup;
    private com.bablsoft.accessflow.apigov.api.ApiConnectorNotificationLookupService apiConnectorLookup;
    private com.bablsoft.accessflow.deploygov.api.DeploymentNotificationLookupService deploymentLookup;
    private com.bablsoft.accessflow.schemachange.api.SchemaChangeNotificationLookupService schemaChangeLookup;
    private com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService permissionHolderLookup;
    private DatasourceLookupService datasourceLookup;
    private NotificationContextBuilder builder;

    private final UUID orgId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID submitterId = UUID.randomUUID();
    private final UUID queryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        queryRequestLookup = mock(QueryRequestLookupService.class);
        queryRequestStateService = mock(QueryRequestStateService.class);
        when(queryRequestStateService.listDecisions(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of());
        reviewPlanLookup = mock(ReviewPlanLookupService.class);
        aiLookup = mock(AiAnalysisLookupService.class);
        datasourceAdmin = mock(DatasourceAdminService.class);
        userQuery = mock(UserQueryService.class);
        localizationConfig = mock(LocalizationConfigService.class);
        behaviorAnomalyLookup = mock(BehaviorAnomalyLookupService.class);
        attestationLookup = mock(AttestationCampaignLookupService.class);
        apiRequestLookup = mock(com.bablsoft.accessflow.apigov.api.ApiRequestNotificationLookupService.class);
        apiConnectorLookup = mock(com.bablsoft.accessflow.apigov.api.ApiConnectorNotificationLookupService.class);
        deploymentLookup = mock(com.bablsoft.accessflow.deploygov.api.DeploymentNotificationLookupService.class);
        schemaChangeLookup = mock(com.bablsoft.accessflow.schemachange.api.SchemaChangeNotificationLookupService.class);
        permissionHolderLookup = mock(com.bablsoft.accessflow.core.api.RolePermissionHolderLookupService.class);
        datasourceLookup = mock(DatasourceLookupService.class);
        var props = new NotificationsProperties(
                URI.create("https://app.example.test/"),
                NotificationsProperties.Retry.defaults(),
                null,
                null, null);
        builder = new NotificationContextBuilder(queryRequestLookup, queryRequestStateService,
                reviewPlanLookup,
                aiLookup, datasourceAdmin, userQuery, localizationConfig, behaviorAnomalyLookup,
                attestationLookup, apiRequestLookup, apiConnectorLookup, deploymentLookup, schemaChangeLookup,
                permissionHolderLookup, props, datasourceLookup);

        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(snapshot()));
        when(datasourceAdmin.getForAdmin(eq(datasourceId), eq(orgId))).thenReturn(datasourceView());
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "alice@example.com", UserRoleType.ANALYST)));
        when(aiLookup.findByQueryRequestId(queryId)).thenReturn(Optional.of(
                new AiAnalysisSummaryView(UUID.randomUUID(), queryId, RiskLevel.HIGH, 80, "danger",
                        false, null)));
        when(localizationConfig.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en"), "en", "en"));
    }

    @Test
    void lookupPlanChannelIdsReturnsEmptyWhenPlanMissing() {
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        assertThat(builder.lookupPlanChannelIds(datasourceId)).isEmpty();
    }

    @Test
    void lookupPlanChannelIdsForwardsListFromSnapshot() {
        var ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(List.of(), ids)));
        assertThat(builder.lookupPlanChannelIds(datasourceId)).containsExactlyElementsOf(ids);
    }

    @Test
    void buildReturnsEmptyWhenQueryUnknown() {
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.empty());
        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null);
        assertThat(ctx).isEmpty();
    }

    @Test
    void buildPopulatesAllFieldsForQuerySubmittedFromExplicitApprover() {
        var reviewerId = UUID.randomUUID();
        var rule = new ApproverRule(reviewerId, null, 1);
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(List.of(rule), List.of())));
        when(userQuery.findById(reviewerId)).thenReturn(Optional.of(user(reviewerId,
                "rev@example.com", UserRoleType.REVIEWER)));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.organizationId()).isEqualTo(orgId);
        assertThat(ctx.datasourceName()).isEqualTo("Production");
        assertThat(ctx.submitterEmail()).isEqualTo("alice@example.com");
        assertThat(ctx.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(ctx.aiSummary()).isEqualTo("danger");
        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("rev@example.com");
        assertThat(ctx.reviewUrl().toString()).isEqualTo(
                "https://app.example.test/queries/" + queryId);
    }

    @Test
    void querySubmittedDeduplicatesRoleAndUserBasedRules() {
        var reviewerId = UUID.randomUUID();
        var rules = List.of(
                new ApproverRule(reviewerId, null, 1),
                new ApproverRule(null, "REVIEWER", 1));
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(rules, List.of())));
        var reviewer = user(reviewerId, "rev@example.com", UserRoleType.REVIEWER);
        when(userQuery.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.REVIEWER))
                .thenReturn(List.of(reviewer));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).hasSize(1);
    }

    @Test
    void querySubmittedExcludesSubmitterFromReviewerSet() {
        var rules = List.of(new ApproverRule(null, "REVIEWER", 1));
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(rules, List.of())));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.REVIEWER))
                .thenReturn(List.of(user(submitterId, "alice@example.com", UserRoleType.REVIEWER)));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void querySubmittedTakesOnlyLowestStage() {
        var stage1Reviewer = UUID.randomUUID();
        var stage2Reviewer = UUID.randomUUID();
        var rules = List.of(
                new ApproverRule(stage1Reviewer, null, 1),
                new ApproverRule(stage2Reviewer, null, 2));
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(rules, List.of())));
        when(userQuery.findById(stage1Reviewer)).thenReturn(Optional.of(
                user(stage1Reviewer, "stage1@example.com", UserRoleType.REVIEWER)));
        when(userQuery.findById(stage2Reviewer)).thenReturn(Optional.of(
                user(stage2Reviewer, "stage2@example.com", UserRoleType.REVIEWER)));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("stage1@example.com");
    }

    @Test
    void querySubmittedReturnsEmptyWhenPlanMissingAndNobodyHoldsReviewOverride() {
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void querySubmittedOnAPlanlessDatasourceGoesToActiveReviewOverrideHoldersButNotTheSubmitter() {
        var admin = UUID.randomUUID();
        var inactiveAdmin = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        var overrideOnly = UUID.randomUUID();
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.QUERY_REVIEW))
                .thenReturn(List.of(admin, inactiveAdmin, submitterId));
        // A custom role with the override but without QUERY_REVIEW cannot decide, so is not told.
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.REVIEW_OVERRIDE))
                .thenReturn(List.of(admin, overrideOnly, inactiveAdmin, submitterId));
        when(userQuery.findByIds(List.of(admin, inactiveAdmin, submitterId))).thenReturn(List.of(
                user(admin, "admin@example.com", UserRoleType.ADMIN),
                new UserView(inactiveAdmin, "gone@example.com", "Gone", UserRoleType.ADMIN, orgId,
                        false, AuthProviderType.LOCAL, "hash", null, null, false, Instant.now()),
                user(submitterId, "alice@example.com", UserRoleType.ADMIN)));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("admin@example.com");
    }

    @Test
    void querySubmittedReturnsEmptyWhenNoApprovers() {
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(List.of(), List.of())));
        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void querySubmittedSkipsInactiveReviewers() {
        var reviewerId = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(List.of(new ApproverRule(reviewerId, null, 1)), List.of())));
        var inactive = new UserView(reviewerId, "rev@example.com", "Rev",
                UserRoleType.REVIEWER, orgId, false, AuthProviderType.LOCAL,
                "h", null, null, false, Instant.now());
        when(userQuery.findById(reviewerId)).thenReturn(Optional.of(inactive));

        var ctx = builder.build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void queryEscalatedTargetsSameReviewerSetAsQuerySubmitted() {
        var reviewerId = UUID.randomUUID();
        var rule = new ApproverRule(reviewerId, null, 1);
        when(reviewPlanLookup.findForDatasource(datasourceId))
                .thenReturn(Optional.of(plan(List.of(rule), List.of())));
        when(userQuery.findById(reviewerId)).thenReturn(Optional.of(user(reviewerId,
                "rev@example.com", UserRoleType.REVIEWER)));

        var submitted = builder
                .build(NotificationEventType.QUERY_SUBMITTED, queryId, null, null, null)
                .orElseThrow();
        var escalated = builder
                .build(NotificationEventType.QUERY_ESCALATED, queryId, null, null, null)
                .orElseThrow();

        assertThat(escalated.eventType()).isEqualTo(NotificationEventType.QUERY_ESCALATED);
        assertThat(escalated.recipients()).extracting(RecipientView::email)
                .containsExactly("rev@example.com");
        assertThat(escalated.recipients())
                .containsExactlyElementsOf(submitted.recipients());
    }

    @Test
    void queryApprovedRecipientsContainOnlySubmitter() {
        var reviewerId = UUID.randomUUID();
        when(userQuery.findById(reviewerId)).thenReturn(Optional.of(
                user(reviewerId, "bob@example.com", UserRoleType.ADMIN)));

        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId,
                reviewerId, "comment", null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("alice@example.com");
        assertThat(ctx.reviewerUserId()).isEqualTo(reviewerId);
        assertThat(ctx.reviewerDisplayName()).isEqualTo("Bob");
        assertThat(ctx.reviewerComment()).isEqualTo("comment");
    }

    @Test
    void queryRejectedRecipientsContainOnlySubmitter() {
        var ctx = builder.build(NotificationEventType.QUERY_REJECTED, queryId, null,
                "no thanks", null).orElseThrow();
        assertThat(ctx.recipients()).hasSize(1);
        assertThat(ctx.recipients().get(0).email()).isEqualTo("alice@example.com");
        assertThat(ctx.reviewerUserId()).isNull();
    }

    @Test
    void buildQueryExecutedCarriesOutcomeAndTargetsSubmitterOnly() {
        var ctx = builder.buildQueryExecuted(queryId, QueryStatus.EXECUTED, 42L, 1_500L)
                .orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.QUERY_EXECUTED);
        assertThat(ctx.executionStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(ctx.executionRowsAffected()).isEqualTo(42L);
        assertThat(ctx.executionDurationMs()).isEqualTo(1_500L);
        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("alice@example.com");
    }

    @Test
    void buildQueryExecutedReturnsEmptyWhenQueryUnknown() {
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.empty());
        assertThat(builder.buildQueryExecuted(queryId, QueryStatus.FAILED, null, 10L)).isEmpty();
    }

    @Test
    void aiHighRiskRecipientsAreActiveAdmins() {
        var adminA = user(UUID.randomUUID(), "a@example.com", UserRoleType.ADMIN);
        var adminB = user(UUID.randomUUID(), "b@example.com", UserRoleType.ADMIN);
        var inactive = new UserView(UUID.randomUUID(), "c@example.com", "C",
                UserRoleType.ADMIN, orgId, false, AuthProviderType.LOCAL, "h", null, null, false, Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(adminA, adminB, inactive));

        var ctx = builder.build(NotificationEventType.AI_HIGH_RISK, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactlyInAnyOrder("a@example.com", "b@example.com");
    }

    @Test
    void testEventRecipientsContainSubmitter() {
        var ctx = builder.build(NotificationEventType.TEST, queryId, null, null, null).orElseThrow();
        assertThat(ctx.recipients()).hasSize(1);
        assertThat(ctx.recipients().get(0).email()).isEqualTo("alice@example.com");
    }

    @Test
    void testEventReturnsEmptyRecipientsWhenSubmitterMissing() {
        when(userQuery.findById(submitterId)).thenReturn(Optional.empty());
        var ctx = builder.build(NotificationEventType.TEST, queryId, null, null, null).orElseThrow();
        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void buildHandlesMissingAiAnalysisGracefully() {
        when(aiLookup.findByQueryRequestId(queryId)).thenReturn(Optional.empty());
        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.riskLevel()).isNull();
        assertThat(ctx.riskScore()).isNull();
        assertThat(ctx.aiSummary()).isNull();
    }

    @Test
    void truncateProducesEllipsisWhenSqlExceedsLimit() {
        var longSql = "X".repeat(500);
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, datasourceId, orgId, submitterId,
                        longSql, QueryType.SELECT, false, QueryStatus.PENDING_REVIEW, null,
                        null, null, false)));

        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.sqlPreview200()).hasSize(201).endsWith("…");
        assertThat(ctx.sqlPreview300()).hasSize(301).endsWith("…");
    }

    @Test
    void truncateHandlesNullSqlAsEmptyString() {
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(
                new QueryRequestSnapshot(queryId, datasourceId, orgId, submitterId,
                        null, QueryType.SELECT, false, QueryStatus.PENDING_REVIEW, null,
                        null, null, false)));

        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.sqlPreview200()).isEmpty();
        assertThat(ctx.sqlPreview300()).isEmpty();
    }

    @Test
    void buildReviewUrlPreservesNonTrailingSlashBase() {
        var props = new NotificationsProperties(
                URI.create("https://no-trailing.example"),
                NotificationsProperties.Retry.defaults(),
                null,
                null, null);
        var b = new NotificationContextBuilder(queryRequestLookup, queryRequestStateService,
                reviewPlanLookup,
                aiLookup, datasourceAdmin, userQuery, localizationConfig, behaviorAnomalyLookup,
                attestationLookup, apiRequestLookup, apiConnectorLookup, deploymentLookup, schemaChangeLookup,
                permissionHolderLookup, props, datasourceLookup);
        var ctx = b.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();
        assertThat(ctx.reviewUrl().toString())
                .isEqualTo("https://no-trailing.example/queries/" + queryId);
    }

    @Test
    void buildPopulatesApprovalTimeoutHoursForReviewTimeout() {
        var ctx = builder.build(NotificationEventType.REVIEW_TIMEOUT, queryId, null, null, 24)
                .orElseThrow();
        assertThat(ctx.approvalTimeoutHours()).isEqualTo(24);
        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("alice@example.com");
    }

    @Test
    void reviewTimeoutFansOutToSubmitterAndActiveOrgAdmins() {
        var adminA = user(UUID.randomUUID(), "admin-a@example.com", UserRoleType.ADMIN);
        var adminB = user(UUID.randomUUID(), "admin-b@example.com", UserRoleType.ADMIN);
        var inactiveAdmin = new UserView(UUID.randomUUID(), "inactive@example.com", "Inactive",
                UserRoleType.ADMIN, orgId, false, AuthProviderType.LOCAL, "h", null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(adminA, adminB, inactiveAdmin));

        var ctx = builder.build(NotificationEventType.REVIEW_TIMEOUT, queryId, null, null, 24)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("alice@example.com", "admin-a@example.com", "admin-b@example.com");
    }

    @Test
    void reviewTimeoutDeduplicatesSubmitterWhoIsAlsoAnAdmin() {
        var submitterAdmin = user(submitterId, "alice@example.com", UserRoleType.ADMIN);
        var otherAdmin = user(UUID.randomUUID(), "admin-b@example.com", UserRoleType.ADMIN);
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(submitterAdmin));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(submitterAdmin, otherAdmin));

        var ctx = builder.build(NotificationEventType.REVIEW_TIMEOUT, queryId, null, null, 24)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("alice@example.com", "admin-b@example.com");
    }

    @Test
    void reviewTimeoutWithoutSubmitterStillFansOutToAdmins() {
        when(userQuery.findById(submitterId)).thenReturn(Optional.empty());
        var admin = user(UUID.randomUUID(), "admin@example.com", UserRoleType.ADMIN);
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));

        var ctx = builder.build(NotificationEventType.REVIEW_TIMEOUT, queryId, null, null, 24)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("admin@example.com");
    }

    @Test
    void buildLeavesApprovalTimeoutHoursNullForNonTimeoutEvents() {
        var approved = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();
        assertThat(approved.approvalTimeoutHours()).isNull();

        var rejected = builder.build(NotificationEventType.QUERY_REJECTED, queryId, null, null, null)
                .orElseThrow();
        assertThat(rejected.approvalTimeoutHours()).isNull();
    }

    @Test
    void buildPopulatesLocaleFromOrgDefault() {
        when(localizationConfig.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en", "es"), "es", "en"));

        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.locale()).isEqualTo("es");
    }

    @Test
    void buildPassesThroughNullLocaleFromOrgConfig() {
        when(localizationConfig.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of(), null, null));

        var ctx = builder.build(NotificationEventType.QUERY_APPROVED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.locale()).isNull();
    }

    @Test
    void buildWeeklyDigestResolvesOwnerRecipientAndCarriesCounts() {
        var userId = UUID.randomUUID();
        when(userQuery.findById(userId))
                .thenReturn(Optional.of(user(userId, "me@example.com", UserRoleType.ANALYST)));
        var event = new WeeklyDigestReadyEvent(orgId, userId,
                LocalDate.of(2026, 6, 22), LocalDate.of(2026, 6, 29), 5, 2, 1, 3);

        var ctx = builder.buildWeeklyDigest(event).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.WEEKLY_DIGEST);
        assertThat(ctx.recipients()).extracting(RecipientView::email).containsExactly("me@example.com");
        assertThat(ctx.reviewUrl().toString()).isEqualTo("https://app.example.test/dashboard");
        assertThat(ctx.digest().totalQueries()).isEqualTo(5);
        assertThat(ctx.digest().pendingApprovals()).isEqualTo(2);
        assertThat(ctx.digest().openAnomalies()).isEqualTo(1);
        assertThat(ctx.digest().openSuggestions()).isEqualTo(3);
    }

    @Test
    void buildWeeklyDigestEmptyWhenUserMissingOrInactive() {
        var userId = UUID.randomUUID();
        when(userQuery.findById(userId)).thenReturn(Optional.empty());
        var event = new WeeklyDigestReadyEvent(orgId, userId,
                LocalDate.of(2026, 6, 22), LocalDate.of(2026, 6, 29), 0, 0, 0, 0);
        assertThat(builder.buildWeeklyDigest(event)).isEmpty();
    }

    /** Admins triage an anomaly; the flagged user is not one of its notification recipients. */
    @Test
    void buildAnomalyAddressesActiveAdminsOnlyAndCarriesTheSignal() {
        var anomalyId = UUID.randomUUID();
        var flaggedUser = UUID.randomUUID();
        var admin = UUID.randomUUID();
        when(behaviorAnomalyLookup.findById(orgId, anomalyId)).thenReturn(Optional.of(
                anomalyView(anomalyId, flaggedUser, "Alice", "alice@example.com")));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of(
                user(admin, "admin@example.com", UserRoleType.ADMIN),
                new UserView(UUID.randomUUID(), "gone@example.com", "Gone", UserRoleType.ADMIN,
                        orgId, false, AuthProviderType.LOCAL, "hash", null, null, false,
                        Instant.now())));

        var ctx = builder.buildAnomaly(anomalyId, orgId).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.ANOMALY_DETECTED);
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(admin);
        assertThat(ctx.queryRequestId()).isNull();
        assertThat(ctx.anomalyId()).isEqualTo(anomalyId);
        assertThat(ctx.anomalyFeature()).isEqualTo("query_count");
        assertThat(ctx.anomalyScore()).isEqualTo(4.2);
        assertThat(ctx.anomalyObservedValue()).isEqualTo(200.0);
        assertThat(ctx.anomalyBaselineMean()).isEqualTo(5.0);
        assertThat(ctx.anomalyUserLabel()).isEqualTo("Alice");
        assertThat(ctx.submitterEmail()).isEqualTo("alice@example.com");
        assertThat(ctx.datasourceName()).isEqualTo("orders-prod");
        assertThat(ctx.aiSummary()).isEqualTo("Sudden spike in query volume");
        assertThat(ctx.reviewUrl().toString()).isEqualTo("https://app.example.test/admin/anomalies");
    }

    @Test
    void buildAnomalyLabelsTheUserByEmailThenByIdWithoutADisplayName() {
        var byEmail = UUID.randomUUID();
        var byId = UUID.randomUUID();
        var flaggedUser = UUID.randomUUID();
        when(behaviorAnomalyLookup.findById(orgId, byEmail)).thenReturn(Optional.of(
                anomalyView(byEmail, flaggedUser, " ", "alice@example.com")));
        when(behaviorAnomalyLookup.findById(orgId, byId)).thenReturn(Optional.of(
                anomalyView(byId, flaggedUser, null, null)));

        assertThat(builder.buildAnomaly(byEmail, orgId).orElseThrow().anomalyUserLabel())
                .isEqualTo("alice@example.com");
        assertThat(builder.buildAnomaly(byId, orgId).orElseThrow().anomalyUserLabel())
                .isEqualTo(flaggedUser.toString());
    }

    @Test
    void buildAnomalyEmptyWhenAnomalyMissing() {
        var anomalyId = UUID.randomUUID();
        when(behaviorAnomalyLookup.findById(orgId, anomalyId)).thenReturn(Optional.empty());
        assertThat(builder.buildAnomaly(anomalyId, orgId)).isEmpty();
    }

    private BehaviorAnomalyView anomalyView(UUID anomalyId, UUID flaggedUser, String displayName,
                                            String email) {
        return new BehaviorAnomalyView(anomalyId, orgId, flaggedUser, displayName, email,
                datasourceId, "orders-prod", "query_count", 4.2, 200.0, 5.0, 0.0, null,
                "Sudden spike in query volume", BehaviorAnomalyStatus.OPEN,
                Instant.parse("2026-03-10T11:00:30Z"), null, null,
                Instant.parse("2026-03-10T10:00:00Z"), Instant.parse("2026-03-10T11:00:00Z"));
    }

    @Test
    void buildAttestationCampaignResolvesRecipientsAndFields() {
        var campaignId = UUID.randomUUID();
        var recipientId = UUID.randomUUID();
        when(attestationLookup.findSummary(campaignId)).thenReturn(Optional.of(
                new AttestationCampaignSummary(campaignId, orgId, "Q3 review",
                        Instant.parse("2026-07-08T00:00:00Z"))));
        when(attestationLookup.findRecipientUserIds(campaignId))
                .thenReturn(java.util.Set.of(recipientId));
        when(userQuery.findById(recipientId)).thenReturn(Optional.of(
                user(recipientId, "rev@example.com", UserRoleType.REVIEWER)));
        when(localizationConfig.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en"), "en", "en"));

        var ctx = builder.buildAttestationCampaign(campaignId, orgId).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.ATTESTATION_CAMPAIGN_OPENED);
        assertThat(ctx.attestationCampaignName()).isEqualTo("Q3 review");
        assertThat(ctx.attestationDueAt()).isEqualTo(Instant.parse("2026-07-08T00:00:00Z"));
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(recipientId);
        assertThat(ctx.reviewUrl().toString()).endsWith("/reviews/attestations");
    }

    @Test
    void buildLifecycleErasureNotifiesActiveSubmitterAndNamesTheDatasource() {
        var submitter = UUID.randomUUID();
        when(userQuery.findById(submitter)).thenReturn(Optional.of(
                user(submitter, "subject@example.com", UserRoleType.ANALYST)));
        when(datasourceLookup.findRef(datasourceId))
                .thenReturn(Optional.of(new DatasourceRef(datasourceId, "orders-prod")));

        var ctx = builder.buildLifecycleErasure(erasureApproved(submitter)).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.ERASURE_APPROVED);
        assertThat(ctx.organizationId()).isEqualTo(orgId);
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(submitter);
        assertThat(ctx.datasourceId()).isEqualTo(datasourceId);
        assertThat(ctx.datasourceName()).isEqualTo("orders-prod");
        assertThat(ctx.queryRequestId()).isNull();
    }

    /** The lookup that throws for an id it cannot find is never asked: a miss is not an error here. */
    @Test
    void buildLifecycleErasureLeavesADatasourceItCannotFindUnnamed() {
        var submitter = UUID.randomUUID();
        when(userQuery.findById(submitter)).thenReturn(Optional.of(
                user(submitter, "subject@example.com", UserRoleType.ANALYST)));
        when(datasourceLookup.findRef(datasourceId)).thenReturn(Optional.empty());

        var ctx = builder.buildLifecycleErasure(erasureApproved(submitter)).orElseThrow();

        assertThat(ctx.datasourceName()).isNull();
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(submitter);
        verifyNoInteractions(datasourceAdmin);
    }

    @Test
    void buildLifecycleErasureEmptyWhenSubmitterUnknown() {
        var submitter = UUID.randomUUID();
        when(userQuery.findById(submitter)).thenReturn(Optional.empty());

        assertThat(builder.buildLifecycleErasure(erasureApproved(submitter))).isEmpty();
    }

    @Test
    void buildLifecycleErasureEmptyWhenSubmitterInactive() {
        var submitter = UUID.randomUUID();
        when(userQuery.findById(submitter)).thenReturn(Optional.of(
                new UserView(submitter, "left@example.com", "Left", UserRoleType.ANALYST, orgId,
                        false, AuthProviderType.LOCAL, "hash", null, null, false, Instant.now())));

        assertThat(builder.buildLifecycleErasure(erasureApproved(submitter))).isEmpty();
    }

    private ErasureRequestApprovedEvent erasureApproved(UUID submitter) {
        return new ErasureRequestApprovedEvent(UUID.randomUUID(), orgId, UUID.randomUUID(),
                submitter, datasourceId);
    }

    @Test
    void buildApiRequestPutsIdInApiRequestSlotNotQuerySlot() {
        var apiRequestId = UUID.randomUUID();
        when(apiRequestLookup.find(apiRequestId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.apigov.api.ApiRequestNotificationView(
                        apiRequestId, orgId, UUID.randomUUID(), "Payments API", submitterId,
                        null, "POST", "/v1/charges",
                        com.bablsoft.accessflow.core.api.SubmissionReason.USER_SUBMITTED,
                        RiskLevel.LOW, 10, "ok")));

        var ctx = builder.buildApiRequest(
                NotificationEventType.API_REQUEST_SUBMITTED, apiRequestId).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.API_REQUEST_SUBMITTED);
        assertThat(ctx.queryRequestId()).isNull();
        assertThat(ctx.apiRequestId()).isEqualTo(apiRequestId);
        assertThat(ctx.datasourceName()).isEqualTo("Payments API");
        assertThat(ctx.reviewUrl().toString())
                .isEqualTo("https://app.example.test/api-requests/" + apiRequestId);
    }

    @ParameterizedTest
    @CsvSource({
            "API_REQUEST_EXECUTED, EMERGENCY_ACCESS, true",
            "API_REQUEST_EXECUTED, USER_SUBMITTED, false",
            "API_REQUEST_FAILED, EMERGENCY_ACCESS, false",
            "API_REQUEST_SUBMITTED, USER_SUBMITTED, false"})
    void emergencyAccessMarksOnlyTheApiBreakGlassAlert(
            NotificationEventType eventType,
            com.bablsoft.accessflow.core.api.SubmissionReason reason, boolean expected) {
        var apiRequestId = UUID.randomUUID();
        when(apiRequestLookup.find(apiRequestId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.apigov.api.ApiRequestNotificationView(
                        apiRequestId, orgId, UUID.randomUUID(), "Payments API", submitterId,
                        null, "POST", "/v1/charges", reason, RiskLevel.LOW, 10, "ok")));

        var ctx = builder.buildApiRequest(eventType, apiRequestId).orElseThrow();

        assertThat(ctx.emergencyAccess()).isEqualTo(expected);
        assertThat(ctx.apiRequestId()).isEqualTo(apiRequestId);
    }

    @Test
    void buildApiRequestEmptyWhenRequestMissing() {
        var apiRequestId = UUID.randomUUID();
        when(apiRequestLookup.find(apiRequestId)).thenReturn(Optional.empty());
        assertThat(builder.buildApiRequest(
                NotificationEventType.API_REQUEST_SUBMITTED, apiRequestId)).isEmpty();
    }

    @Test
    void buildDeploymentPutsIdInDeploymentSlotAndPipelineInDatasourceName() {
        var deploymentRequestId = UUID.randomUUID();
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of());

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_SUBMITTED,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.DEPLOYMENT_SUBMITTED);
        assertThat(ctx.queryRequestId()).isNull();
        assertThat(ctx.apiRequestId()).isNull();
        assertThat(ctx.deploymentRequestId()).isEqualTo(deploymentRequestId);
        assertThat(ctx.datasourceName()).isEqualTo("payments-pipeline");
        assertThat(ctx.environmentName()).isEqualTo("production");
        assertThat(ctx.deploymentVersion()).isEqualTo("2.4.1");
        assertThat(ctx.justification()).isEqualTo("ship it");
        assertThat(ctx.reviewUrl()).hasToString(
                "https://app.example.test/deployments/" + deploymentRequestId);
        assertThat(ctx.deployment()).isEqualTo(new NotificationContext.DeploymentDetails(
                "abc123", "ghcr.io/acme/payments:2.4.1", "https://ci.example/runs/42", true,
                "Quarter-end freeze"));
    }

    @Test
    void deploymentSubmittedFansOutToActiveEligibleReviewers() {
        var deploymentRequestId = UUID.randomUUID();
        var active = user(UUID.randomUUID(), "rev@example.com", UserRoleType.REVIEWER);
        var inactive = new UserView(UUID.randomUUID(), "gone@example.com", "Gone",
                UserRoleType.REVIEWER, orgId, false, AuthProviderType.LOCAL,
                "h", null, null, false, Instant.now());
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(active.id(), inactive.id()));
        when(userQuery.findByIds(List.of(active.id(), inactive.id())))
                .thenReturn(List.of(active, inactive));

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_SUBMITTED,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(active.id());
    }

    @Test
    void deploymentDecisionsNotifyTheActiveSubmitterOnly() {
        var deploymentRequestId = UUID.randomUUID();
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));

        for (var eventType : List.of(NotificationEventType.DEPLOYMENT_APPROVED,
                NotificationEventType.DEPLOYMENT_REJECTED)) {
            var ctx = builder.buildDeployment(eventType, deploymentRequestId, null,
                    "review_timeout").orElseThrow();
            assertThat(ctx.recipients()).extracting(RecipientView::userId)
                    .containsExactly(submitterId);
            assertThat(ctx.deploymentDecisionReason()).isEqualTo("review_timeout");
        }
    }

    @Test
    void deploymentOutcomeFailureNotifiesTheGrantingApprovers() {
        var deploymentRequestId = UUID.randomUUID();
        var approver = user(UUID.randomUUID(), "approver@example.com", UserRoleType.REVIEWER);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findApproverUserIds(deploymentRequestId))
                .thenReturn(List.of(approver.id()));
        when(userQuery.findByIds(List.of(approver.id()))).thenReturn(List.of(approver));

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_OUTCOME_FAILED,
                deploymentRequestId,
                com.bablsoft.accessflow.deploygov.api.DeploymentOutcome.FAILED, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(approver.id());
        assertThat(ctx.deploymentOutcome())
                .isEqualTo(com.bablsoft.accessflow.deploygov.api.DeploymentOutcome.FAILED);
    }

    @Test
    void deploymentVerificationFailureNotifiesApproversAndTheSubmitterOnce() {
        var deploymentRequestId = UUID.randomUUID();
        var approver = user(UUID.randomUUID(), "approver@example.com", UserRoleType.REVIEWER);
        var submitter = user(submitterId, "dev@example.com", UserRoleType.ANALYST);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(submitter));
        // The submitter also approved (a no-op in practice, but must not duplicate the recipient).
        when(deploymentLookup.findApproverUserIds(deploymentRequestId))
                .thenReturn(List.of(approver.id(), submitterId));
        when(userQuery.findByIds(List.of(approver.id(), submitterId)))
                .thenReturn(List.of(approver, submitter));

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                deploymentRequestId, null, "health: 3/3 failed samples").orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(approver.id(), submitterId);
        assertThat(ctx.deploymentDecisionReason()).isEqualTo("health: 3/3 failed samples");
        assertThat(ctx.deploymentOutcome()).isNull();
    }

    @Test
    void deploymentVerificationFailureWithoutApproversReachesOnlyTheActiveSubmitter() {
        var deploymentRequestId = UUID.randomUUID();
        var submitter = user(submitterId, "dev@example.com", UserRoleType.ANALYST);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(submitter));
        when(deploymentLookup.findApproverUserIds(deploymentRequestId)).thenReturn(List.of());
        when(userQuery.findByIds(List.of(submitterId))).thenReturn(List.of(submitter));

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                deploymentRequestId, null, "x").orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(submitterId);
    }

    @Test
    void deploymentVerificationFailureFiltersInactiveRecipients() {
        var deploymentRequestId = UUID.randomUUID();
        var approver = user(UUID.randomUUID(), "approver@example.com", UserRoleType.REVIEWER);
        var submitter = user(submitterId, "dev@example.com", UserRoleType.ANALYST);
        var inactiveSubmitter = new UserView(submitterId, "dev@example.com", "Bob",
                UserRoleType.ANALYST, orgId, false, AuthProviderType.LOCAL, "hash", null, null,
                false, Instant.now());
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(submitter));
        when(deploymentLookup.findApproverUserIds(deploymentRequestId))
                .thenReturn(List.of(approver.id()));
        when(userQuery.findByIds(List.of(approver.id(), submitterId)))
                .thenReturn(List.of(approver, inactiveSubmitter));

        var ctx = builder.buildDeployment(NotificationEventType.DEPLOYMENT_VERIFICATION_FAILED,
                deploymentRequestId, null, "x").orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(approver.id());
    }

    @Test
    void deploymentBreakGlassFansOutToActiveOrgAdmins() {
        var deploymentRequestId = UUID.randomUUID();
        var admin = user(UUID.randomUUID(), "admin@example.com", UserRoleType.ADMIN);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));

        var ctx = builder.buildDeployment(
                NotificationEventType.DEPLOYMENT_BREAK_GLASS_EXECUTED, deploymentRequestId,
                null, null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(admin.id());
    }

    @Test
    void deploymentNudgeRemindsOnlyTheUndecidedEligibleReviewers() {
        var deploymentRequestId = UUID.randomUUID();
        var undecided = user(UUID.randomUUID(), "waiting@example.com", UserRoleType.REVIEWER);
        var decided = user(UUID.randomUUID(), "done@example.com", UserRoleType.REVIEWER);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(undecided.id(), decided.id(), submitterId));
        when(deploymentLookup.findDecidedReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(decided.id()));
        when(userQuery.findByIds(List.of(undecided.id()))).thenReturn(List.of(undecided));

        var ctx = builder.buildDeployment(NotificationEventType.REVIEW_NUDGE,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(undecided.id());
        assertThat(ctx.deploymentRequestId()).isEqualTo(deploymentRequestId);
    }

    @Test
    void deploymentEscalationAddsActiveAdminsButNeverTheSubmitter() {
        var deploymentRequestId = UUID.randomUUID();
        var undecided = user(UUID.randomUUID(), "waiting@example.com", UserRoleType.REVIEWER);
        var decided = user(UUID.randomUUID(), "done@example.com", UserRoleType.REVIEWER);
        var admin = user(UUID.randomUUID(), "admin@example.com", UserRoleType.ADMIN);
        var inactiveAdmin = new UserView(UUID.randomUUID(), "gone@example.com", "Gone",
                UserRoleType.ADMIN, orgId, false, AuthProviderType.LOCAL,
                "h", null, null, false, Instant.now());
        // The submitter is an admin here, and must still not be told about their own deployment.
        var submitterAdmin = user(submitterId, "dev@example.com", UserRoleType.ADMIN);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(submitterAdmin));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(undecided.id(), decided.id()));
        when(deploymentLookup.findDecidedReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(decided.id()));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin, inactiveAdmin, submitterAdmin));
        when(userQuery.findByIds(List.of(undecided.id(), admin.id(), inactiveAdmin.id())))
                .thenReturn(List.of(undecided, admin, inactiveAdmin));

        var ctx = builder.buildDeployment(NotificationEventType.REVIEW_ESCALATED,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(undecided.id(), admin.id())
                .doesNotContain(submitterId, decided.id());
    }

    @Test
    void deploymentNudgeWithEveryoneDecidedNotifiesNobody() {
        var deploymentRequestId = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(reviewer));
        when(deploymentLookup.findDecidedReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(reviewer));

        var ctx = builder.buildDeployment(NotificationEventType.REVIEW_NUDGE,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.recipients()).isEmpty();
    }

    @Test
    void buildDeploymentEmptyWhenRequestMissing() {
        var deploymentRequestId = UUID.randomUUID();
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.empty());
        assertThat(builder.buildDeployment(NotificationEventType.DEPLOYMENT_APPROVED,
                deploymentRequestId, null, null)).isEmpty();
    }

    @Test
    void buildSchemaChangePromotionCarriesThePromotionAndThePipeline() {
        var promotionId = UUID.randomUUID();
        var promoterId = UUID.randomUUID();
        var reviewer = user(UUID.randomUUID(), "rev@example.com", UserRoleType.REVIEWER);
        when(schemaChangeLookup.findPromotion(promotionId)).thenReturn(Optional.of(promotionView(promotionId,
                promoterId)));
        when(userQuery.findById(promoterId)).thenReturn(Optional.of(user(promoterId, "dba@example.com",
                UserRoleType.ANALYST)));
        when(schemaChangeLookup.findEligibleReviewerUserIds(promotionId)).thenReturn(List.of(reviewer.id()));
        when(userQuery.findByIds(List.of(reviewer.id()))).thenReturn(List.of(reviewer));

        var ctx = builder.buildSchemaChangePromotion(NotificationEventType.SCHEMA_CHANGE_PROMOTION_SUBMITTED,
                promotionId).orElseThrow();

        assertThat(ctx.schemaChangePromotionId()).isEqualTo(promotionId);
        assertThat(ctx.queryRequestId()).isNull();
        assertThat(ctx.deploymentRequestId()).isNull();
        assertThat(ctx.datasourceName()).isEqualTo("billing");
        assertThat(ctx.environmentName()).isEqualTo("staging");
        assertThat(ctx.schemaChangeSetName()).isEqualTo("add-invoice-index");
        assertThat(ctx.schemaChangeStatus()).isEqualTo("PARTIALLY_APPLIED");
        assertThat(ctx.schemaChangeErrorMessage()).isEqualTo("boom");
        assertThat(ctx.submitterEmail()).isEqualTo("dba@example.com");
        // The email links where the bell does: the group review queue the promotion is decided on.
        assertThat(ctx.reviewUrl()).hasToString("https://app.example.test/request-groups/reviews");
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(reviewer.id());
    }

    @Test
    void schemaChangeOutcomesNotifyTheActivePromoterOnly() {
        var promotionId = UUID.randomUUID();
        var promoterId = UUID.randomUUID();
        when(schemaChangeLookup.findPromotion(promotionId)).thenReturn(Optional.of(promotionView(promotionId,
                promoterId)));
        when(userQuery.findById(promoterId)).thenReturn(Optional.of(user(promoterId, "dba@example.com",
                UserRoleType.ANALYST)));

        for (var type : List.of(NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED,
                NotificationEventType.SCHEMA_CHANGE_PROMOTION_FAILED)) {
            var ctx = builder.buildSchemaChangePromotion(type, promotionId).orElseThrow();
            assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(promoterId);
            assertThat(ctx.reviewUrl()).hasToString("https://app.example.test/request-groups");
        }
    }

    @Test
    void aPromotionWithoutAPromoterHasNoOutcomeRecipient() {
        var promotionId = UUID.randomUUID();
        when(schemaChangeLookup.findPromotion(promotionId)).thenReturn(Optional.of(promotionView(promotionId,
                null)));

        var ctx = builder.buildSchemaChangePromotion(NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED,
                promotionId).orElseThrow();

        assertThat(ctx.recipients()).isEmpty();
        assertThat(ctx.submitterEmail()).isNull();
    }

    @Test
    void buildSchemaChangePromotionEmptyWhenMissing() {
        var promotionId = UUID.randomUUID();
        when(schemaChangeLookup.findPromotion(promotionId)).thenReturn(Optional.empty());
        assertThat(builder.buildSchemaChangePromotion(NotificationEventType.SCHEMA_CHANGE_PROMOTION_APPLIED,
                promotionId)).isEmpty();
    }

    @Test
    void driftGoesToActiveSchemaChangeManageHolders() {
        var pipelineId = UUID.randomUUID();
        var environmentId = UUID.randomUUID();
        var manager = user(UUID.randomUUID(), "mgr@example.com", UserRoleType.ADMIN);
        when(schemaChangeLookup.findDriftTarget(orgId, pipelineId, environmentId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.schemachange.api.SchemaDriftNotificationView(orgId, pipelineId,
                        "billing", environmentId, "staging")));
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.SCHEMA_CHANGE_MANAGE)).thenReturn(List.of(manager.id()));
        when(userQuery.findByIds(List.of(manager.id()))).thenReturn(List.of(manager));

        var ctx = builder.buildSchemaDrift(new com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent(
                UUID.randomUUID(), orgId, pipelineId, environmentId, 5)).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.SCHEMA_DRIFT_DETECTED);
        assertThat(ctx.driftNewFindingCount()).isEqualTo(5);
        assertThat(ctx.datasourceId()).isEqualTo(pipelineId);
        assertThat(ctx.datasourceName()).isEqualTo("billing");
        assertThat(ctx.environmentName()).isEqualTo("staging");
        assertThat(ctx.schemaChangePromotionId()).isNull();
        assertThat(ctx.reviewUrl().toString()).isEqualTo("https://app.example.test/schema-drift");
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(manager.id());
    }

    @Test
    void buildSchemaDriftEmptyWhenTheTargetIsGone() {
        when(schemaChangeLookup.findDriftTarget(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(Optional.empty());
        assertThat(builder.buildSchemaDrift(new com.bablsoft.accessflow.schemachange.events.SchemaDriftDetectedEvent(
                UUID.randomUUID(), orgId, UUID.randomUUID(), UUID.randomUUID(), 1))).isEmpty();
    }

    private com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent budgetEvent(boolean exhausted) {
        return new com.bablsoft.accessflow.core.events.DataBudgetThresholdCrossedEvent(orgId, submitterId,
                datasourceId, UUID.randomUUID(), "daily-reads", exhausted, 80, exhausted ? 100 : 82,
                1000L, 5_000_000L, exhausted ? 1000L : 820L, 1_200_000L, 1440,
                com.bablsoft.accessflow.core.api.DataBudgetBreachAction.REJECT);
    }

    @Test
    void dataBudgetWarningGoesToTheUserOnly() {
        var alice = user(submitterId, "alice@example.com", UserRoleType.ANALYST);
        when(userQuery.findByIds(List.of(submitterId))).thenReturn(List.of(alice));

        var ctx = builder.buildDataBudget(budgetEvent(false)).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.DATA_BUDGET_THRESHOLD_REACHED);
        assertThat(ctx.isDataBudgetEvent()).isTrue();
        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(submitterId);
        assertThat(ctx.datasourceId()).isEqualTo(datasourceId);
        assertThat(ctx.datasourceName()).isEqualTo("Production");
        assertThat(ctx.submitterEmail()).isEqualTo("alice@example.com");
        assertThat(ctx.dataBudget().budgetName()).isEqualTo("daily-reads");
        assertThat(ctx.dataBudget().usedPercent()).isEqualTo(82);
        assertThat(ctx.reviewUrl()).hasToString("https://app.example.test/editor");
        org.mockito.Mockito.verifyNoInteractions(permissionHolderLookup);
    }

    @Test
    void dataBudgetExhaustionAlsoReachesBudgetManagersWithoutDuplicates() {
        var alice = user(submitterId, "alice@example.com", UserRoleType.ANALYST);
        var manager = user(UUID.randomUUID(), "mgr@example.com", UserRoleType.ADMIN);
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.DATA_BUDGET_MANAGE))
                .thenReturn(List.of(manager.id(), submitterId));
        when(userQuery.findByIds(List.of(submitterId, manager.id()))).thenReturn(List.of(alice, manager));

        var ctx = builder.buildDataBudget(budgetEvent(true)).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.DATA_BUDGET_EXHAUSTED);
        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactly(submitterId, manager.id());
        assertThat(ctx.dataBudget().exhausted()).isTrue();
    }

    @Test
    void dataBudgetSurvivesADeletedDatasource() {
        var alice = user(submitterId, "alice@example.com", UserRoleType.ANALYST);
        when(userQuery.findByIds(List.of(submitterId))).thenReturn(List.of(alice));
        when(datasourceAdmin.getForAdmin(eq(datasourceId), eq(orgId)))
                .thenThrow(new com.bablsoft.accessflow.core.api.DatasourceNotFoundException(datasourceId));

        var ctx = builder.buildDataBudget(budgetEvent(false)).orElseThrow();

        assertThat(ctx.datasourceName()).isNull();
    }

    @Test
    void dataBudgetEmptyWhenNobodyActiveIsLeft() {
        when(userQuery.findByIds(List.of(submitterId))).thenReturn(List.of());

        assertThat(builder.buildDataBudget(budgetEvent(false))).isEmpty();
    }

    private com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionNotificationView promotionView(
            UUID promotionId, UUID promoterId) {
        return new com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionNotificationView(promotionId,
                orgId, UUID.randomUUID(), "add-invoice-index", UUID.randomUUID(), "billing", UUID.randomUUID(),
                "staging", UUID.randomUUID(), promoterId,
                com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionStatus.PARTIALLY_APPLIED, "boom");
    }

    private com.bablsoft.accessflow.deploygov.api.DeploymentNotificationView deploymentView(
            UUID deploymentRequestId) {
        return deploymentView(deploymentRequestId, null);
    }

    private com.bablsoft.accessflow.deploygov.api.DeploymentNotificationView deploymentView(
            UUID deploymentRequestId, UUID onBehalfOfUserId) {
        return new com.bablsoft.accessflow.deploygov.api.DeploymentNotificationView(
                deploymentRequestId, orgId, UUID.randomUUID(), "payments-pipeline", "production",
                "2.4.1", submitterId, onBehalfOfUserId, QueryStatus.PENDING_REVIEW,
                com.bablsoft.accessflow.core.api.SubmissionReason.USER_SUBMITTED,
                "ship it", RiskLevel.LOW, 10, "ok", true, "abc123",
                "ghcr.io/acme/payments:2.4.1", "https://ci.example/runs/42", "Quarter-end freeze");
    }

    @Test
    void buildAttestationCampaignEmptyWhenCampaignMissing() {
        var campaignId = UUID.randomUUID();
        when(attestationLookup.findSummary(campaignId)).thenReturn(Optional.empty());
        assertThat(builder.buildAttestationCampaign(campaignId, orgId)).isEmpty();
    }

    private QueryRequestSnapshot snapshot() {
        return new QueryRequestSnapshot(queryId, datasourceId, orgId, submitterId,
                "SELECT 1", QueryType.SELECT, false, QueryStatus.PENDING_REVIEW, null,
                null, null, false);
    }

    @Test
    void buildApiConnectorTargetsActiveAdminsWithConnectorUrl() {
        var connectorId = UUID.randomUUID();
        when(apiConnectorLookup.find(connectorId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.apigov.api.ApiConnectorNotificationView(connectorId, orgId, "Stripe")));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(user(UUID.randomUUID(), "admin@example.com", UserRoleType.ADMIN)));

        var ctx = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED, connectorId, null).orElseThrow();

        assertThat(ctx.datasourceName()).isEqualTo("Stripe");
        assertThat(ctx.datasourceId()).isEqualTo(connectorId);
        assertThat(ctx.reviewerComment()).isNull();
        assertThat(ctx.recipients()).extracting(RecipientView::email).contains("admin@example.com");
        assertThat(ctx.reviewUrl().toString()).endsWith("/api-connectors/" + connectorId + "/settings");
    }

    @Test
    void buildApiConnectorCarriesDetailAndDriftTabLink() {
        var connectorId = UUID.randomUUID();
        when(apiConnectorLookup.find(connectorId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.apigov.api.ApiConnectorNotificationView(connectorId, orgId, "Stripe")));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of());

        var drift = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "4").orElseThrow();
        var unhealthy = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_UNHEALTHY, connectorId, "Connection refused").orElseThrow();

        assertThat(drift.reviewerComment()).isEqualTo("4");
        assertThat(drift.apiSchemaAutoAccepted()).isNull();
        var autoAccepted = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_DRIFT, connectorId, "4", true).orElseThrow();
        assertThat(autoAccepted.apiSchemaAutoAccepted()).isTrue();
        assertThat(drift.reviewUrl().toString()).endsWith("/api-connectors/" + connectorId + "/settings?tab=drift");
        assertThat(unhealthy.reviewerComment()).isEqualTo("Connection refused");
        assertThat(unhealthy.reviewUrl().toString()).endsWith("/settings");

        var budget = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_BUDGET_EXCEEDED, connectorId, "12.5 / 10").orElseThrow();
        assertThat(budget.reviewerComment()).isEqualTo("12.5 / 10");
        assertThat(budget.reviewUrl().toString()).endsWith("/api-connectors/" + connectorId + "/settings");

        var stale = builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_SECRET_STALE, connectorId, "2026-03-01").orElseThrow();
        assertThat(stale.reviewerComment()).isEqualTo("2026-03-01");
        assertThat(stale.reviewUrl().toString()).endsWith("/api-connectors/" + connectorId + "/settings");
    }

    @Test
    void buildApiConnectorEmptyWhenUnknown() {
        var connectorId = UUID.randomUUID();
        when(apiConnectorLookup.find(connectorId)).thenReturn(Optional.empty());
        assertThat(builder.buildApiConnector(
                NotificationEventType.API_CONNECTOR_OAUTH2_TOKEN_FAILED, connectorId, null)).isEmpty();
    }

    private UserView user(UUID id, String email, UserRoleType role) {
        return new UserView(id, email, "Bob", role, orgId, true, AuthProviderType.LOCAL,
                "hash", null, null, false, Instant.now());
    }

    private DatasourceView datasourceView() {
        return new DatasourceView(datasourceId, orgId, "Production", DbType.POSTGRESQL,
                "host", 5432, "db", "user", SslMode.DISABLE, 5, 1000,
                false, true, UUID.randomUUID(), true, null, false, null, null, null,
                null, null, true, Instant.now());
    }

    // ------------------------------------------------------- #622 escalation / nudge recipients

    @Test
    void escalationAndNudgeTargetTheStageTheRequestIsBlockedOn() {
        var stageOne = UUID.randomUUID();
        var stageTwo = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(stageOne, null, 1), new ApproverRule(stageTwo, null, 2)),
                List.of())));
        when(userQuery.findById(stageOne)).thenReturn(Optional.of(user(stageOne,
                "one@example.com", UserRoleType.REVIEWER)));
        when(userQuery.findById(stageTwo)).thenReturn(Optional.of(user(stageTwo,
                "two@example.com", UserRoleType.REVIEWER)));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of());
        // Stage 1 has approved, so the request is now waiting on stage 2.
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of(
                new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, stageOne,
                        DecisionType.APPROVED, null, 1, Instant.now())));

        var escalated = builder.build(NotificationEventType.REVIEW_ESCALATED, queryId, null, null,
                null).orElseThrow();
        var nudged = builder.build(NotificationEventType.REVIEW_NUDGE, queryId, null, null, null)
                .orElseThrow();

        // The stage-1 reviewer already did their job; reminding them and not the stage-2 approver
        // holding the request up is the exact failure this feature exists to prevent.
        assertThat(escalated.recipients()).extracting(RecipientView::email)
                .containsExactly("two@example.com");
        assertThat(nudged.recipients()).extracting(RecipientView::email)
                .containsExactly("two@example.com");
    }

    @Test
    void escalationAddsOrgAdminsAndDeduplicates() {
        var reviewerAdmin = UUID.randomUUID();
        var otherAdmin = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(reviewerAdmin, null, 1)), List.of())));
        when(userQuery.findById(reviewerAdmin)).thenReturn(Optional.of(user(reviewerAdmin,
                "both@example.com", UserRoleType.ADMIN)));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of(
                user(reviewerAdmin, "both@example.com", UserRoleType.ADMIN),
                user(otherAdmin, "admin@example.com", UserRoleType.ADMIN)));

        var ctx = builder.build(NotificationEventType.REVIEW_ESCALATED, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("both@example.com", "admin@example.com");
    }

    @Test
    void nudgeDeliberatelyDoesNotCopyAdmins() {
        var reviewer = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(reviewer, null, 1)), List.of())));
        when(userQuery.findById(reviewer)).thenReturn(Optional.of(user(reviewer,
                "rev@example.com", UserRoleType.REVIEWER)));

        var ctx = builder.build(NotificationEventType.REVIEW_NUDGE, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("rev@example.com");
    }

    /** #1455: with no plan the query waits on the REVIEW_OVERRIDE holders, so a nudge reminds them. */
    @Test
    void nudgeOnAPlanlessDatasourceGoesToTheReviewOverrideHolders() {
        var admin = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.QUERY_REVIEW))
                .thenReturn(List.of(admin, submitterId));
        when(permissionHolderLookup.findUserIdsWithPermission(orgId,
                com.bablsoft.accessflow.core.api.Permission.REVIEW_OVERRIDE))
                .thenReturn(List.of(admin, submitterId));
        when(userQuery.findByIds(List.of(admin, submitterId))).thenReturn(List.of(
                user(admin, "admin@example.com", UserRoleType.ADMIN),
                user(submitterId, "alice@example.com", UserRoleType.ADMIN)));

        var ctx = builder.build(NotificationEventType.REVIEW_NUDGE, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("admin@example.com");
    }

    /** #1455: an approver rule may name the human a service account submitted for; they cannot decide. */
    @Test
    void queryNudgeReachesNeitherTheSubmitterNorTheHumanTheyActedFor() {
        var principal = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(new QueryRequestSnapshot(
                queryId, datasourceId, orgId, submitterId, "SELECT 1", QueryType.SELECT, false,
                QueryStatus.PENDING_REVIEW, null, null, null, false, null, null, null, null,
                principal)));
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(principal, null, 1), new ApproverRule(submitterId, null, 1),
                        new ApproverRule(reviewer, null, 1)), List.of())));
        for (var id : List.of(principal, reviewer)) {
            when(userQuery.findById(id)).thenReturn(Optional.of(user(id, id + "@example.com",
                    UserRoleType.REVIEWER)));
        }

        var ctx = builder.build(NotificationEventType.REVIEW_NUDGE, queryId, null, null, null)
                .orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(reviewer);

        // The reviewer half of an escalation is resolved the same way.
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of());
        assertThat(builder.build(NotificationEventType.REVIEW_ESCALATED, queryId, null, null, null)
                .orElseThrow().recipients()).extracting(RecipientView::userId).containsExactly(reviewer);
    }

    @Test
    void apiNudgeReachesNeitherTheSubmitterNorTheHumanTheyActedFor() {
        var apiRequestId = UUID.randomUUID();
        var principal = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        when(apiRequestLookup.find(apiRequestId)).thenReturn(Optional.of(
                new com.bablsoft.accessflow.apigov.api.ApiRequestNotificationView(
                        apiRequestId, orgId, UUID.randomUUID(), "Payments API", submitterId,
                        principal, "POST", "/v1/charges",
                        com.bablsoft.accessflow.core.api.SubmissionReason.USER_SUBMITTED,
                        RiskLevel.LOW, 10, "ok")));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.REVIEWER)).thenReturn(List.of(
                user(principal, "principal@example.com", UserRoleType.REVIEWER),
                user(submitterId, "alice@example.com", UserRoleType.REVIEWER),
                user(reviewer, "rev@example.com", UserRoleType.REVIEWER)));
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN)).thenReturn(List.of());

        var nudged = builder.buildApiRequest(NotificationEventType.REVIEW_NUDGE, apiRequestId).orElseThrow();
        var submitted = builder.buildApiRequest(NotificationEventType.API_REQUEST_SUBMITTED, apiRequestId)
                .orElseThrow();

        assertThat(nudged.recipients()).extracting(RecipientView::userId).containsExactly(reviewer);
        // The submission alert keeps its audience: only the reminder changed.
        assertThat(submitted.recipients()).extracting(RecipientView::userId)
                .containsExactly(principal, reviewer);
    }

    @Test
    void deploymentNudgeReachesNeitherTheSubmitterNorTheHumanTheyActedFor() {
        var deploymentRequestId = UUID.randomUUID();
        var principal = UUID.randomUUID();
        var reviewer = user(UUID.randomUUID(), "rev@example.com", UserRoleType.REVIEWER);
        when(deploymentLookup.find(deploymentRequestId)).thenReturn(Optional.of(deploymentView(
                deploymentRequestId, principal)));
        when(userQuery.findById(submitterId)).thenReturn(Optional.of(user(submitterId,
                "dev@example.com", UserRoleType.ANALYST)));
        when(deploymentLookup.findEligibleReviewerUserIds(deploymentRequestId))
                .thenReturn(List.of(principal, reviewer.id(), submitterId));
        when(deploymentLookup.findDecidedReviewerUserIds(deploymentRequestId)).thenReturn(List.of());
        when(userQuery.findByIds(List.of(reviewer.id()))).thenReturn(List.of(reviewer));

        var ctx = builder.buildDeployment(NotificationEventType.REVIEW_NUDGE,
                deploymentRequestId, null, null).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId).containsExactly(reviewer.id());
    }

    private ReviewPlanSnapshot plan(List<ApproverRule> rules, List<UUID> notifyChannelIds) {
        var maxStage = rules.stream().mapToInt(ApproverRule::stage).max().orElse(0);
        return new ReviewPlanSnapshot(UUID.randomUUID(), orgId, true, true, 1, false,
                maxStage, rules, notifyChannelIds);
    }

    private static <T> T any(Class<T> type) {
        return org.mockito.ArgumentMatchers.any(type);
    }

    // ------------------------------------------------------------------ #625 grant staleness

    /**
     * The context is built through a 41-component positional constructor with 27 bare nulls, so a
     * misplaced argument compiles silently and only shows up as a wrong field in a rendered email.
     * These assertions pin each field the template actually reads.
     */
    @Test
    void buildGrantStaleTargetsAdminsAndCarriesTheGrantFields() {
        var admin = new UserView(UUID.randomUUID(), "admin@example.test", "Admin",
                UserRoleType.ADMIN, orgId, true, AuthProviderType.LOCAL, null, null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));
        var summaryId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var resourceId = UUID.randomUUID();

        var ctx = builder.buildGrantStale(new GrantStaleEvent(orgId, summaryId, userId,
                "dev@example.test", GrantResourceKind.API_CONNECTOR, resourceId, "billing", 94L,
                GrantUsageRecommendation.STALE)).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.GRANT_STALE);
        assertThat(ctx.organizationId()).isEqualTo(orgId);
        // The granted resource rides in the datasource* fields for both grant kinds.
        assertThat(ctx.datasourceId()).isEqualTo(resourceId);
        assertThat(ctx.datasourceName()).isEqualTo("billing");
        // ...and the grant holder in the submitter* fields.
        assertThat(ctx.submittedByUserId()).isEqualTo(userId);
        assertThat(ctx.submitterEmail()).isEqualTo("dev@example.test");
        assertThat(ctx.grantResourceKind()).isEqualTo(GrantResourceKind.API_CONNECTOR);
        assertThat(ctx.grantDaysSinceLastUse()).isEqualTo(94L);
        assertThat(ctx.grantRecommendation()).isEqualTo(GrantUsageRecommendation.STALE);
        assertThat(ctx.reviewUrl())
                .hasToString("https://app.example.test/admin/over-provisioned-access");
        assertThat(ctx.recipients()).singleElement()
                .satisfies(r -> assertThat(r.email()).isEqualTo("admin@example.test"));
        // Not query-backed: nothing from the query path may leak in.
        assertThat(ctx.queryRequestId()).isNull();
        assertThat(ctx.apiRequestId()).isNull();
        assertThat(ctx.anomalyId()).isNull();
    }

    /** Never used is a null day count, not zero — the template renders the two differently. */
    @Test
    void buildGrantStaleKeepsNeverUsedAsANullDayCount() {
        var admin = new UserView(UUID.randomUUID(), "admin@example.test", "Admin",
                UserRoleType.ADMIN, orgId, true, AuthProviderType.LOCAL, null, null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));

        var ctx = builder.buildGrantStale(new GrantStaleEvent(orgId, UUID.randomUUID(),
                UUID.randomUUID(), "dev@example.test", GrantResourceKind.DATASOURCE,
                UUID.randomUUID(), "analytics", null,
                GrantUsageRecommendation.NEVER_USED)).orElseThrow();

        assertThat(ctx.grantDaysSinceLastUse()).isNull();
    }

    // ------------------------------------------------------------- #626 sensitive result export

    /**
     * Same positional-constructor trap as GRANT_STALE (now 44 components): pin every field the
     * templates and payload builder actually read.
     */
    @Test
    void buildSensitiveResultExportedTargetsAdminsAndCarriesTheExportFields() {
        var admin = new UserView(UUID.randomUUID(), "admin@example.test", "Admin",
                UserRoleType.ADMIN, orgId, true, AuthProviderType.LOCAL, null, null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));
        var queryRequestId = UUID.randomUUID();
        var exporterId = UUID.randomUUID();

        var ctx = builder.buildSensitiveResultExported(new SensitiveResultExportedEvent(
                orgId, queryRequestId, datasourceId, exporterId, "analyst@example.test",
                "CSV", 128L, true,
                List.of(DataClassification.PCI, DataClassification.PHI),
                "endpoint")).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.SENSITIVE_RESULT_EXPORTED);
        assertThat(ctx.organizationId()).isEqualTo(orgId);
        assertThat(ctx.queryRequestId()).isEqualTo(queryRequestId);
        assertThat(ctx.datasourceId()).isEqualTo(datasourceId);
        assertThat(ctx.datasourceName()).isEqualTo("Production");
        // The exporter (not necessarily the query's submitter) rides in the submitter* fields.
        assertThat(ctx.submittedByUserId()).isEqualTo(exporterId);
        assertThat(ctx.submitterEmail()).isEqualTo("analyst@example.test");
        assertThat(ctx.exportFormat()).isEqualTo("CSV");
        assertThat(ctx.exportClassifications()).isEqualTo("PCI, PHI");
        assertThat(ctx.exportTrigger()).isEqualTo("endpoint");
        assertThat(ctx.executionRowsAffected()).isEqualTo(128L);
        assertThat(ctx.reviewUrl())
                .hasToString("https://app.example.test/queries/" + queryRequestId);
        assertThat(ctx.recipients()).singleElement()
                .satisfies(r -> assertThat(r.email()).isEqualTo("admin@example.test"));
        // Not built through the query path: nothing query-shaped may leak in.
        assertThat(ctx.queryType()).isNull();
        assertThat(ctx.fullSqlText()).isNull();
        assertThat(ctx.apiRequestId()).isNull();
    }

    @Test
    void buildSensitiveResultExportedSurvivesADeletedDatasource() {
        var admin = new UserView(UUID.randomUUID(), "admin@example.test", "Admin",
                UserRoleType.ADMIN, orgId, true, AuthProviderType.LOCAL, null, null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(admin));
        var goneDatasource = UUID.randomUUID();
        when(datasourceAdmin.getForAdmin(goneDatasource, orgId))
                .thenThrow(new RuntimeException("gone"));

        var ctx = builder.buildSensitiveResultExported(new SensitiveResultExportedEvent(
                orgId, UUID.randomUUID(), goneDatasource, UUID.randomUUID(), "a@example.test",
                "PDF", 1L, false, List.of(DataClassification.PII),
                "email_attachment")).orElseThrow();

        assertThat(ctx.datasourceName()).isNull();
        assertThat(ctx.exportTrigger()).isEqualTo("email_attachment");
    }

    @Test
    void buildSensitiveResultExportedReturnsEmptyWithoutActiveAdmins() {
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of());

        assertThat(builder.buildSensitiveResultExported(new SensitiveResultExportedEvent(
                orgId, UUID.randomUUID(), datasourceId, UUID.randomUUID(), "a@example.test",
                "CSV", 1L, false, List.of(DataClassification.PII), "endpoint"))).isEmpty();
    }

    @Test
    void buildGrantStaleSkipsInactiveAdminsAndReturnsEmptyWhenNoneRemain() {
        var inactive = new UserView(UUID.randomUUID(), "gone@example.test", "Gone",
                UserRoleType.ADMIN, orgId, false, AuthProviderType.LOCAL, null, null, null, false,
                Instant.now());
        when(userQuery.findByOrganizationAndRole(orgId, UserRoleType.ADMIN))
                .thenReturn(List.of(inactive));

        assertThat(builder.buildGrantStale(new GrantStaleEvent(orgId, UUID.randomUUID(),
                UUID.randomUUID(), "dev@example.test", GrantResourceKind.DATASOURCE,
                UUID.randomUUID(), "analytics", 10L, GrantUsageRecommendation.STALE))).isEmpty();
    }

    // ------------------------------------------------------------ #1365 stage hand-over recipients

    @Test
    void stageAdvanceTargetsTheStageAfterTheCompletedOne() {
        var stageOne = UUID.randomUUID();
        var stageTwo = UUID.randomUUID();
        var stageThree = UUID.randomUUID();
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(stageOne, null, 1), new ApproverRule(stageTwo, null, 2),
                        new ApproverRule(stageThree, null, 3)),
                List.of())));
        when(userQuery.findById(stageTwo)).thenReturn(Optional.of(user(stageTwo,
                "two@example.com", UserRoleType.REVIEWER)));
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of(
                new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, stageOne,
                        DecisionType.APPROVED, null, 1, Instant.now())));

        var ctx = builder.buildStageAdvanced(queryId, 1).orElseThrow();

        assertThat(ctx.eventType()).isEqualTo(NotificationEventType.REVIEW_STAGE_ADVANCED);
        assertThat(ctx.recipients()).extracting(RecipientView::email)
                .containsExactly("two@example.com");
    }

    @Test
    void stageAdvanceLeavesOutSubmitterPrincipalAndThoseWhoAlreadyDecidedAtTheNextStage() {
        var decided = UUID.randomUUID();
        var bothStages = UUID.randomUUID();
        var delegator = UUID.randomUUID();
        var principal = UUID.randomUUID();
        var fresh = UUID.randomUUID();
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(new QueryRequestSnapshot(
                queryId, datasourceId, orgId, submitterId, "SELECT 1", QueryType.SELECT, false,
                QueryStatus.PENDING_REVIEW, null, null, null, false, null, null, null, null,
                principal)));
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(bothStages, null, 1),
                        new ApproverRule(bothStages, null, 2),
                        new ApproverRule(decided, null, 2),
                        new ApproverRule(delegator, null, 2),
                        new ApproverRule(principal, null, 2),
                        new ApproverRule(submitterId, null, 2),
                        new ApproverRule(fresh, null, 2)),
                List.of())));
        for (var id : List.of(bothStages, decided, delegator, principal, fresh)) {
            when(userQuery.findById(id)).thenReturn(Optional.of(user(id, id + "@example.com",
                    UserRoleType.REVIEWER)));
        }
        // "bothStages" approved stage 1 and still owes the stage-2 vote. By the time this runs,
        // "decided" has already voted at stage 2 and a delegate has voted there for "delegator".
        when(queryRequestStateService.listDecisions(queryId)).thenReturn(List.of(
                new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, bothStages,
                        DecisionType.APPROVED, null, 1, Instant.now()),
                new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, decided,
                        DecisionType.REQUESTED_CHANGES, null, 2, Instant.now()),
                new ReviewDecisionSnapshot(UUID.randomUUID(), queryId, UUID.randomUUID(),
                        DecisionType.APPROVED, null, 2, Instant.now(), delegator,
                        UUID.randomUUID())));

        var ctx = builder.buildStageAdvanced(queryId, 1).orElseThrow();

        assertThat(ctx.recipients()).extracting(RecipientView::userId)
                .containsExactlyInAnyOrder(bothStages, fresh);
    }

    @Test
    void stageAdvanceIsSkippedOnceTheRequestLeftReview() {
        when(queryRequestLookup.findById(queryId)).thenReturn(Optional.of(new QueryRequestSnapshot(
                queryId, datasourceId, orgId, submitterId, "SELECT 1", QueryType.SELECT, false,
                QueryStatus.REJECTED, null, null, null, false)));

        assertThat(builder.buildStageAdvanced(queryId, 1)).isEmpty();
    }

    @Test
    void stageAdvanceHasNoRecipientsWithoutAPlanOrALaterStage() {
        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.empty());
        assertThat(builder.buildStageAdvanced(queryId, 1).orElseThrow().recipients()).isEmpty();

        when(reviewPlanLookup.findForDatasource(datasourceId)).thenReturn(Optional.of(plan(
                List.of(new ApproverRule(UUID.randomUUID(), null, 1)), List.of())));
        assertThat(builder.buildStageAdvanced(queryId, 1).orElseThrow().recipients()).isEmpty();
    }
}
