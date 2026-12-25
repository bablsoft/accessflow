package com.bablsoft.accessflow.requestgroups;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.ApiCallAnalyzer;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.requestgroups.api.CreateRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupItemInput;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupService;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupTargetKind;
import com.bablsoft.accessflow.requestgroups.api.RequestGroupView;
import com.bablsoft.accessflow.requestgroups.api.SubmitRequestGroupCommand;
import com.bablsoft.accessflow.requestgroups.events.RequestGroupSubmittedEvent;
import com.bablsoft.accessflow.requestgroups.internal.StrandedGroupAnalysisReconciler;
import com.bablsoft.accessflow.requestgroups.internal.config.RequestGroupsProperties;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import com.bablsoft.accessflow.requestgroups.internal.scheduled.StrandedGroupAnalysisJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A failed member analysis must never strand its group in {@code PENDING_AI}. The services the
 * listener calls are {@code @Transactional}, so one that throws inside the listener's transaction
 * marks it rollback-only even though the exception is caught — which only shows with the real
 * services and real transactions. No AI provider is configured here unless a test says so.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class GroupAiAnalysisFailSafeIntegrationTest {

    @Autowired RequestGroupService requestGroupService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ApiConnectorRepository connectorRepository;
    @Autowired AiConfigRepository aiConfigRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired StringRedisTemplate redisTemplate;
    @Autowired RequestGroupRepository requestGroupRepository;
    @Autowired StrandedGroupAnalysisReconciler reconciler;
    @Autowired Clock clock;
    @MockitoSpyBean ApiCallAnalyzer apiCallAnalyzer;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private ReviewPlanEntity plan;

    @BeforeEach
    void setUp() {
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("admin-" + UUID.randomUUID() + "@example.com");
        submitter.setDisplayName("Admin");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ADMIN);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        plan = new ReviewPlanEntity();
        plan.setId(UUID.randomUUID());
        plan.setOrganization(organization);
        plan.setName("plan-" + UUID.randomUUID());
        plan.setRequiresAiReview(true);
        plan.setRequiresHumanApproval(true);
        plan.setMinApprovalsRequired(2);
        plan.setApprovalTimeoutHours(24);
        plan.setAutoApproveReads(false);
        reviewPlanRepository.save(plan);
    }

    @Test
    void anApiMemberWithoutAnAiProviderStillSendsTheGroupToReview() {
        var groupId = submit(apiMember(0, connector().getId(), "/v1/things"));

        var view = awaitPendingReview(groupId);

        assertThat(view.requiredApprovals()).isEqualTo(2);
        assertThat(view.items()).singleElement()
                .satisfies(item -> assertThat(item.aiRiskLevel()).isNull());
    }

    /** #580: AI off, or on with nothing bound, is a skip — not a failed call that spends a limiter slot. */
    @Test
    void membersWithoutAiAreNotAnalyzedAndFollowTheirReviewPlans() {
        var datasource = unreachableDatasource();
        datasource.setAiAnalysisEnabled(false);
        datasourceRepository.save(datasource);
        var disabled = connector();
        disabled.setAiAnalysisEnabled(false);
        disabled.setAiConfigId(UUID.randomUUID());
        connectorRepository.save(disabled);

        var groupId = submit(queryMember(0, datasource.getId()), apiMember(1, disabled.getId(), "/v1/off"),
                apiMember(2, connector().getId(), "/v1/unbound"));

        assertThat(awaitPendingReview(groupId).requiredApprovals()).isEqualTo(2);
        verify(apiCallAnalyzer, never()).analyzeApiCall(argThat(
                input -> input != null && List.of("/v1/off", "/v1/unbound").contains(input.path())));
        assertThat(redisTemplate.keys("accessflow:ai:ratelimit:" + organization.getId() + ":*")).isEmpty();
    }

    /** #580: the submitted event is lost with the process, so the group is recovered by age. */
    @Test
    void aGroupWhoseAnalysisWasLostIsRecovered() {
        plan.setRequiresHumanApproval(false);
        reviewPlanRepository.save(plan);
        var bound = connector();
        bound.setAiConfigId(UUID.randomUUID());
        connectorRepository.save(bound);
        var withAi = stranded(apiMember(0, bound.getId(), "/v1/things"), "2 hours");
        var withoutAi = stranded(apiMember(0, connector().getId(), "/v1/things"), "2 hours");
        var recent = stranded(apiMember(0, connector().getId(), "/v1/things"), "5 minutes");

        new StrandedGroupAnalysisJob(requestGroupRepository, reconciler, new RequestGroupsProperties(null),
                clock).run();

        assertThat(view(withAi).status()).isEqualTo(RequestGroupStatus.PENDING_REVIEW);
        assertThat(view(withAi).requiredApprovals()).isEqualTo(1);
        assertThat(view(withoutAi).status()).isEqualTo(RequestGroupStatus.APPROVED);
        assertThat(view(recent).status()).isEqualTo(RequestGroupStatus.PENDING_AI);
    }

    private UUID stranded(RequestGroupItemInput member, String age) {
        var groupId = draft(member);
        jdbcTemplate.update("UPDATE request_groups SET status = 'PENDING_AI', "
                + "updated_at = now() - cast(? as interval) WHERE id = ?", age, groupId);
        return groupId;
    }

    /** Schema introspection of the unreachable host throws out of a transactional core service. */
    @Test
    void aQueryMemberOnAnUnreachableDatabaseStillSendsTheGroupToReview() {
        var groupId = submit(queryMember(0, unreachableDatasource().getId()));

        var view = awaitPendingReview(groupId);

        assertThat(view.requiredApprovals()).isEqualTo(2);
        assertThat(view.items()).singleElement()
                .satisfies(item -> assertThat(item.aiRiskLevel()).isNull());
    }

    /** The commit that used to be lost must not turn an AI outage into an unreviewed approval. */
    @Test
    void aFailedAnalysisForcesReviewWhenThePlanNeedsNoHuman() {
        plan.setRequiresHumanApproval(false);
        reviewPlanRepository.save(plan);
        var groupId = submit(queryMember(0, unreachableDatasource().getId()));

        assertThat(awaitPendingReview(groupId).requiredApprovals()).isEqualTo(1);
    }

    @Test
    void aFailedMemberKeepsTheOtherMembersAnalysis() {
        var connector = connector();
        connector.setAiConfigId(UUID.randomUUID());
        connectorRepository.save(connector);
        doReturn(new AiAnalysisResult(80, RiskLevel.HIGH, "risky", List.of(), false, null,
                AiProviderType.ANTHROPIC, "m", 1, 1, List.of(), List.of()))
                .when(apiCallAnalyzer).analyzeApiCall(argThat(
                        input -> input != null && "/v1/analyzed".equals(input.path())));
        var groupId = submit(apiMember(0, connector.getId(), "/v1/analyzed"),
                apiMember(1, connector.getId(), "/v1/fails"));

        var view = awaitPendingReview(groupId);

        assertThat(view.aiRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(view.aiRiskScore()).isEqualTo(80);
        assertThat(view.items().get(0).aiRiskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(view.items().get(1).aiRiskLevel()).isNull();
        assertThat(jdbcTemplate.queryForList("SELECT i.id FROM request_group_items i "
                + "JOIN ai_analyses a ON a.id = i.ai_analysis_id AND a.request_group_item_id = i.id "
                + "WHERE i.group_id = ?", UUID.class, groupId))
                .containsExactly(view.items().get(0).id());
    }

    /** A connector deleted after submission fails the analysis and the review-plan lookup alike. */
    @Test
    void anUnresolvableReviewPlanStillSendsTheGroupToReview() {
        var connector = connector();
        var groupId = draft(apiMember(0, connector.getId(), "/v1/things"));
        connectorRepository.deleteById(connector.getId());

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbcTemplate.update("UPDATE request_groups SET status = 'PENDING_AI' WHERE id = ?", groupId);
            eventPublisher.publishEvent(new RequestGroupSubmittedEvent(groupId));
        });

        assertThat(awaitPendingReview(groupId).requiredApprovals()).isEqualTo(1);
    }

    private RequestGroupView awaitPendingReview(UUID groupId) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                view(groupId).status()).isEqualTo(RequestGroupStatus.PENDING_REVIEW));
        return view(groupId);
    }

    private RequestGroupView view(UUID groupId) {
        return requestGroupService.get(groupId, organization.getId(), submitter.getId(), true);
    }

    private UUID submit(RequestGroupItemInput... members) {
        var groupId = draft(members);
        requestGroupService.submit(new SubmitRequestGroupCommand(groupId, organization.getId(),
                submitter.getId(), true, false, null, null, null));
        return groupId;
    }

    private UUID draft(RequestGroupItemInput... members) {
        return requestGroupService.createDraft(new CreateRequestGroupCommand(organization.getId(),
                submitter.getId(), true, "bundle-" + UUID.randomUUID(), null, false,
                List.of(members))).id();
    }

    private static RequestGroupItemInput apiMember(int order, UUID connectorId, String path) {
        return new RequestGroupItemInput(RequestGroupTargetKind.API_CALL, order, null, null, false,
                connectorId, null, "GET", path, null, null, null, null, null, null, null);
    }

    private static RequestGroupItemInput queryMember(int order, UUID datasourceId) {
        return new RequestGroupItemInput(RequestGroupTargetKind.QUERY, order, datasourceId,
                "SELECT id FROM orders", false, null, null, null, null, null, null, null, null, null,
                null, null);
    }

    private ApiConnectorEntity connector() {
        var connector = new ApiConnectorEntity();
        connector.setId(UUID.randomUUID());
        connector.setOrganizationId(organization.getId());
        connector.setName("connector-" + UUID.randomUUID());
        connector.setProtocol(ApiProtocol.REST);
        connector.setBaseUrl("https://api.test");
        connector.setReviewPlanId(plan.getId());
        return connectorRepository.save(connector);
    }

    private DatasourceEntity unreachableDatasource() {
        var aiConfig = new AiConfigEntity();
        aiConfig.setId(UUID.randomUUID());
        aiConfig.setOrganizationId(organization.getId());
        aiConfig.setName("ai-" + UUID.randomUUID());
        aiConfig.setProvider(AiProviderType.ANTHROPIC);
        aiConfig.setModel("m");
        aiConfigRepository.save(aiConfig);

        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(true);
        datasource.setRequireReviewWrites(true);
        datasource.setReviewPlan(plan);
        datasource.setAiAnalysisEnabled(true);
        datasource.setAiConfigId(aiConfig.getId());
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }
}
