package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.PendingReviewView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewDecisionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanApproverEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDecisionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanApproverRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.bablsoft.accessflow.ListOrderTestSupport.readAllPages;
import static com.bablsoft.accessflow.ListOrderTestSupport.shareCreationTime;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryRequestRepositoryReviewQueueIntegrationTest {

    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired QueryRequestLookupService queryRequestLookupService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired ReviewPlanApproverRepository approverRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired ReviewDecisionRepository reviewDecisionRepository;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private UserEntity reviewer;
    private ReviewPlanEntity plan;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        cleanup();

        organization = saveOrganization();
        submitter = saveUser("submitter", UserRoleType.ANALYST);
        reviewer = saveUser("reviewer", UserRoleType.REVIEWER);
        plan = savePlan();
        datasource = saveDatasource(plan);
    }

    @AfterEach
    void cleanup() {
        reviewDecisionRepository.deleteAll();
        jdbcTemplate.update("DELETE FROM datasource_reviewers");
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        approverRepository.deleteAll();
        reviewPlanRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void findPendingForReviewerReturnsRequestForRoleApprover() {
        saveApprover(plan, null, "REVIEWER", 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"), false, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    @Test
    void theReviewQueuePagesNewestFirstThenByIdWhenNoSortIsRequested() {
        saveApprover(plan, null, "REVIEWER", 1);
        var ids = IntStream.range(0, 7)
                .mapToObj(i -> saveQuery(QueryStatus.PENDING_REVIEW, submitter).getId()).toList();
        var expected = shareCreationTime(jdbcTemplate, "query_requests", "id", ids);

        assertThat(pagedQueue(null)).containsExactlyElementsOf(expected);
        assertThat(pagedQueue(Set.of(datasource.getId()))).containsExactlyElementsOf(expected);
    }

    private List<UUID> pagedQueue(Set<UUID> datasourceIds) {
        return readAllPages(page -> queryRequestLookupService.findPendingForReviewer(organization.getId(),
                reviewer.getId(), List.of(reviewer.getId()), List.of("reviewer"), false, datasourceIds, page),
                PendingReviewView::queryRequestId);
    }

    @Test
    void findPendingForReviewerScopedKeepsOnlyTheListedDatasources() {
        saveApprover(plan, null, "REVIEWER", 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        var datasourceId = pending.getDatasource().getId();

        var inScope = queryRequestRepository.findPendingForReviewerScoped(
                organization.getId(), reviewer.getId(), List.of(reviewer.getId()), List.of("reviewer"),
                false, true, List.of(datasourceId), QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));
        var outOfScope = queryRequestRepository.findPendingForReviewerScoped(
                organization.getId(), reviewer.getId(), List.of(reviewer.getId()), List.of("reviewer"),
                false, true, List.of(UUID.randomUUID()), QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));

        assertThat(inScope.getContent()).extracting(QueryRequestEntity::getId).containsExactly(pending.getId());
        assertThat(outOfScope.getTotalElements()).isZero();
    }

    @Test
    void findPendingForReviewerReturnsRequestForUserApprover() {
        saveApprover(plan, reviewer, null, 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"), false, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    @Test
    void findPendingForReviewerExcludesQueriesSubmittedByTheReviewer() {
        saveApprover(plan, null, "REVIEWER", 1);
        saveQuery(QueryStatus.PENDING_REVIEW, reviewer);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"), false, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isZero();
    }

    @Test
    void findPendingForReviewerExcludesNonPendingReviewStatuses() {
        saveApprover(plan, null, "REVIEWER", 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        saveQuery(QueryStatus.APPROVED, submitter);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"), false, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    private OrganizationEntity saveOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(String prefix, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(prefix + "-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName(prefix);
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private ReviewPlanEntity savePlan() {
        var entity = new ReviewPlanEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganization(organization);
        entity.setName("Plan-" + UUID.randomUUID());
        entity.setRequiresAiReview(true);
        entity.setRequiresHumanApproval(true);
        entity.setMinApprovalsRequired(1);
        entity.setApprovalTimeoutHours(24);
        entity.setAutoApproveReads(false);
        return reviewPlanRepository.save(entity);
    }

    private ReviewPlanApproverEntity saveApprover(ReviewPlanEntity reviewPlan, UserEntity user,
                                                  String role, int stage) {
        var entity = new ReviewPlanApproverEntity();
        entity.setId(UUID.randomUUID());
        entity.setReviewPlan(reviewPlan);
        entity.setUser(user);
        entity.setRole(role);
        entity.setStage(stage);
        return approverRepository.save(entity);
    }

    private DatasourceEntity saveDatasource(ReviewPlanEntity reviewPlan) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(organization);
        ds.setName("DS-" + UUID.randomUUID());
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("db");
        ds.setUsername("u");
        ds.setPasswordEncrypted(encryptionService.encrypt("p"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(5);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(true);
        ds.setActive(true);
        ds.setReviewPlan(reviewPlan);
        return datasourceRepository.save(ds);
    }

    private QueryRequestEntity saveQuery(QueryStatus status, UserEntity submittedBy) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submittedBy);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        return queryRequestRepository.save(query);
    }

    // ------------------------------------------------- batch decisions read (#1363)

    @Test
    void decisionsOfSeveralQueriesComeBackInOneReadOrderedByDecisionTime() {
        var first = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        var second = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        var untouched = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        var other = saveUser("other", UserRoleType.REVIEWER);
        var later = saveDecision(first, other, Instant.parse("2025-01-15T11:00:00Z"));
        var earlier = saveDecision(first, reviewer, Instant.parse("2025-01-15T10:00:00Z"));
        var onSecond = saveDecision(second, reviewer, Instant.parse("2025-01-15T10:30:00Z"));

        var decisions = reviewDecisionRepository.findAllByQueryRequest_IdInOrderByDecidedAtAsc(
                List.of(first.getId(), second.getId(), untouched.getId()));

        assertThat(decisions).extracting(ReviewDecisionEntity::getId)
                .containsExactly(earlier.getId(), onSecond.getId(), later.getId());
    }

    private ReviewDecisionEntity saveDecision(QueryRequestEntity query, UserEntity by,
                                              Instant decidedAt) {
        var decision = new ReviewDecisionEntity();
        decision.setId(UUID.randomUUID());
        decision.setQueryRequest(query);
        decision.setReviewer(by);
        decision.setDecision(DecisionType.APPROVED);
        decision.setStage(1);
        decision.setDecidedAt(decidedAt);
        return reviewDecisionRepository.save(decision);
    }

    // ------------------------------------------------- delegated identities (#622)

    @Test
    void findPendingForReviewerSurfacesRowsMatchedOnlyByADelegatorsUserRule() {
        // The plan names the DELEGATOR by id; the acting reviewer matches no rule of their own.
        var delegator = saveUser("delegator", UserRoleType.REVIEWER);
        saveApprover(plan, delegator, null, 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId(), delegator.getId()), List.of("reviewer"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));

        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    @Test
    void findPendingForReviewerSurfacesRowsMatchedOnlyByADelegatorsRoleRule() {
        saveApprover(plan, null, "AUDITOR", 1);
        saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        // Without the delegator's role in the list the row is invisible...
        var withoutDelegation = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));
        assertThat(withoutDelegation.getContent()).isEmpty();

        // ...and visible once the delegator's role joins it. Role matching is case-insensitive,
        // so the caller lower-cases and the query compares against lower(rpa.role).
        var withDelegation = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer", "auditor"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));
        assertThat(withDelegation.getContent()).hasSize(1);
    }

    @Test
    void findPendingForReviewerStillHidesTheCallersOwnSubmissions() {
        // The submitter exclusion is scalar on the acting user and must stay that way.
        saveApprover(plan, null, "REVIEWER", 1);
        saveQuery(QueryStatus.PENDING_REVIEW, reviewer);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("reviewer"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));

        assertThat(page.getContent()).isEmpty();
    }

    @Test
    void findPendingForReviewerStillShowsRequestsSubmittedByADelegator() {
        // Widening the submitter exclusion to cover delegators would wrongly hide this row: the
        // reviewer matches the REVIEWER rule in their own right, with no delegation involved.
        var delegator = saveUser("delegator", UserRoleType.REVIEWER);
        saveApprover(plan, null, "REVIEWER", 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, delegator);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId(), delegator.getId()), List.of("reviewer"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));

        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    @Test
    void findPendingForReviewerReportsAnAccurateTotalWhenSeveralRulesMatchTheSameQuery() {
        // Two matching approver rules used to fan the join out to two rows per query, which is why
        // the query needed select distinct and a count(distinct q). The exists form has no fan-out.
        var delegator = saveUser("delegator", UserRoleType.REVIEWER);
        saveApprover(plan, null, "REVIEWER", 1);
        saveApprover(plan, delegator, null, 1);
        var pending = saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId(), delegator.getId()), List.of("reviewer"),
                false, QueryStatus.PENDING_REVIEW, PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(pending.getId());
    }

    @Test
    void findPendingForReviewerReturnsPlanlessRowsOnlyWhenAsked() {
        // #1517: a datasource with no review plan has no approver rule to match; only a
        // REVIEW_OVERRIDE holder (includePlanless=true) sees its requests.
        var planned = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        datasource = saveDatasource(null);
        var planless = saveQuery(QueryStatus.PENDING_REVIEW, submitter);

        var withoutOverride = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("admin"), false, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));
        var withOverride = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("admin"), true, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(withoutOverride.getTotalElements()).isZero();
        // The planned row has no approver rule for this caller, so the override does not add it.
        assertThat(withOverride.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(planless.getId())
                .doesNotContain(planned.getId());
        assertThat(withOverride.getTotalElements()).isEqualTo(1);
    }

    @Test
    void findPendingForReviewerStillHidesTheCallersOwnPlanlessSubmission() {
        datasource = saveDatasource(null);
        saveQuery(QueryStatus.PENDING_REVIEW, reviewer);

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("admin"), true, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getTotalElements()).isZero();
    }

    @Test
    void findPendingForReviewerIgnoresReviewerAssignmentsOnAPlanlessDatasource() {
        // #1517: the override is not narrowed by datasource reviewer assignments.
        datasource = saveDatasource(null);
        var planless = saveQuery(QueryStatus.PENDING_REVIEW, submitter);
        var assigned = saveUser("assigned", UserRoleType.REVIEWER);
        jdbcTemplate.update("""
                INSERT INTO datasource_reviewers (id, datasource_id, user_id, created_by)
                VALUES (?, ?, ?, ?)
                """, UUID.randomUUID(), datasource.getId(), assigned.getId(), submitter.getId());

        var page = queryRequestRepository.findPendingForReviewer(
                organization.getId(), reviewer.getId(),
                List.of(reviewer.getId()), List.of("admin"), true, QueryStatus.PENDING_REVIEW,
                PageRequest.of(0, 20));

        assertThat(page.getContent()).extracting(QueryRequestEntity::getId)
                .containsExactly(planless.getId());
    }
}
