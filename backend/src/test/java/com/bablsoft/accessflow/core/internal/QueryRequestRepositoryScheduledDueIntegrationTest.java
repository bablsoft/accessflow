package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.ReviewPlanEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewPlanRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryRequestRepositoryScheduledDueIntegrationTest {

    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired ReviewPlanRepository reviewPlanRepository;
    @Autowired CredentialEncryptionService encryptionService;

    private OrganizationEntity organization;
    private UserEntity submitter;
    private ReviewPlanEntity plan;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        cleanup();
        organization = saveOrganization();
        submitter = saveUser();
        plan = savePlan();
        datasource = saveDatasource(plan);
    }

    @AfterEach
    void cleanup() {
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        reviewPlanRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void findScheduledDueIdsReturnsApprovedRowsWhoseScheduledForIsAtOrBeforeNow() {
        var due = saveQuery(QueryStatus.APPROVED, Instant.now().minusSeconds(60));

        var ids = queryRequestRepository.findScheduledDueIds(Instant.now());

        assertThat(ids).containsExactly(due.getId());
    }

    @Test
    void findScheduledDueIdsSkipsFutureRows() {
        saveQuery(QueryStatus.APPROVED, Instant.now().plusSeconds(3600));

        var ids = queryRequestRepository.findScheduledDueIds(Instant.now());

        assertThat(ids).isEmpty();
    }

    @Test
    void findScheduledDueIdsSkipsNonApprovedRows() {
        saveQuery(QueryStatus.PENDING_REVIEW, Instant.now().minusSeconds(60));
        saveQuery(QueryStatus.EXECUTED, Instant.now().minusSeconds(60));
        saveQuery(QueryStatus.FAILED, Instant.now().minusSeconds(60));

        var ids = queryRequestRepository.findScheduledDueIds(Instant.now());

        assertThat(ids).isEmpty();
    }

    @Test
    void findScheduledDueIdsSkipsApprovedRowsWithoutSchedule() {
        saveQuery(QueryStatus.APPROVED, null);

        var ids = queryRequestRepository.findScheduledDueIds(Instant.now());

        assertThat(ids).isEmpty();
    }

    // #1398
    @Test
    void findScheduledDueIdsSkipsRowsAlreadySentToTheTarget() {
        saveQuery(QueryStatus.APPROVED, Instant.now().minusSeconds(60),
                Instant.now().minusSeconds(30));

        var ids = queryRequestRepository.findScheduledDueIds(Instant.now());

        assertThat(ids).isEmpty();
    }

    @Test
    void findStrandedExecutionIdsReturnsOnlyStampedApprovedRows() {
        var stranded = saveQuery(QueryStatus.APPROVED, null, Instant.now().minusSeconds(30));
        saveQuery(QueryStatus.APPROVED, Instant.now().minusSeconds(60));
        saveQuery(QueryStatus.EXECUTED, null, Instant.now().minusSeconds(30));

        var ids = queryRequestRepository.findStrandedExecutionIds();

        assertThat(ids).containsExactly(stranded.getId());
    }

    private OrganizationEntity saveOrganization() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Primary");
        org.setSlug("primary-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private UserEntity saveUser() {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("submitter-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("Submitter");
        user.setPasswordHash("hash");
        user.setRole(UserRoleType.ANALYST);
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
        entity.setRequiresAiReview(false);
        entity.setRequiresHumanApproval(true);
        entity.setMinApprovalsRequired(1);
        entity.setApprovalTimeoutHours(24);
        entity.setAutoApproveReads(false);
        return reviewPlanRepository.save(entity);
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
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        ds.setReviewPlan(reviewPlan);
        return datasourceRepository.save(ds);
    }

    private QueryRequestEntity saveQuery(QueryStatus status, Instant scheduledFor) {
        return saveQuery(status, scheduledFor, null);
    }

    // Stamped before the first save: re-saving a loaded @Version entity trips the optimistic lock
    // on Linux, where the database truncates the version timestamp to microseconds.
    private QueryRequestEntity saveQuery(QueryStatus status, Instant scheduledFor,
                                         Instant executionStartedAt) {
        var query = new QueryRequestEntity();
        query.setExecutionStartedAt(executionStartedAt);
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        query.setScheduledFor(scheduledFor);
        return queryRequestRepository.save(query);
    }
}
