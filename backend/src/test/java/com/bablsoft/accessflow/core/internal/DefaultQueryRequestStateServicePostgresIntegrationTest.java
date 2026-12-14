package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestStateService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RecordApprovalCommand;
import com.bablsoft.accessflow.core.api.RecordExecutionCommand;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.ReviewDecisionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.HexFormat;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DefaultQueryRequestStateServicePostgresIntegrationTest {

    @Autowired QueryRequestStateService stateService;
    @Autowired QueryRequestLookupService lookupService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired ReviewDecisionRepository reviewDecisionRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private UUID queryRequestId;
    private UUID reviewerId;
    private UUID organizationId;
    private UserEntity submitter;
    private DatasourceEntity datasource;

    @BeforeEach
    void setUp() {
        cleanup();
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        organizationRepository.save(organization);
        organizationId = organization.getId();

        submitter = new UserEntity();
        submitter.setId(UUID.randomUUID());
        submitter.setEmail("submitter-" + UUID.randomUUID() + "@example.com");
        submitter.setDisplayName("Submitter");
        submitter.setPasswordHash("hash");
        submitter.setRole(UserRoleType.ANALYST);
        submitter.setAuthProvider(AuthProviderType.LOCAL);
        submitter.setActive(true);
        submitter.setOrganization(organization);
        userRepository.save(submitter);

        var reviewer = new UserEntity();
        reviewer.setId(UUID.randomUUID());
        reviewer.setEmail("reviewer-" + UUID.randomUUID() + "@example.com");
        reviewer.setDisplayName("Reviewer");
        reviewer.setPasswordHash("hash");
        reviewer.setRole(UserRoleType.REVIEWER);
        reviewer.setAuthProvider(AuthProviderType.LOCAL);
        reviewer.setActive(true);
        reviewer.setOrganization(organization);
        userRepository.save(reviewer);
        reviewerId = reviewer.getId();

        var ds = new DatasourceEntity();
        datasource = ds;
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
        datasourceRepository.save(ds);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(ds);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.PENDING_REVIEW);
        queryRequestRepository.save(query);
        queryRequestId = query.getId();
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("UPDATE query_requests SET ai_analysis_id = NULL");
        reviewDecisionRepository.deleteAll();
        aiAnalysisRepository.deleteAll();
        queryRequestRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void replayingApprovalReturnsExistingDecisionAndDoesNotInsertDuplicate() {
        var first = stateService.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryRequestId, reviewerId, 1, 1, true, "ok"));
        assertThat(first.wasIdempotentReplay()).isFalse();
        assertThat(first.resultingStatus()).isEqualTo(QueryStatus.APPROVED);

        // Reset query back to PENDING_REVIEW so the second call goes through the same path
        // (the unique index would otherwise prevent any second insert anyway).
        var query = queryRequestRepository.findById(queryRequestId).orElseThrow();
        query.setStatus(QueryStatus.PENDING_REVIEW);
        queryRequestRepository.save(query);

        var second = stateService.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryRequestId, reviewerId, 1, 1, true, "still ok"));

        assertThat(second.wasIdempotentReplay()).isTrue();
        assertThat(second.decisionId()).isEqualTo(first.decisionId());
        assertThat(reviewDecisionRepository
                .findAllByQueryRequest_IdOrderByDecidedAtAsc(queryRequestId))
                .hasSize(1);
    }

    @Test
    void rawDuplicateInsertViolatesUniqueIndex() {
        var first = stateService.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryRequestId, reviewerId, 1, 1, true, "ok"));
        assertThat(first.wasIdempotentReplay()).isFalse();

        // Using JdbcTemplate to bypass the service's existence-check confirms the V11 unique
        // index is in place at the DB level — a defense-in-depth backstop against bugs in the
        // service layer.
        Throwable thrown = null;
        try {
            jdbcTemplate.update(
                    "INSERT INTO review_decisions (id, query_request_id, reviewer_id, decision, stage)"
                            + " VALUES (?, ?, ?, 'APPROVED'::decision, ?)",
                    UUID.randomUUID(), queryRequestId, reviewerId, 1);
        } catch (Throwable t) {
            thrown = t;
        }
        assertThat(thrown).isNotNull();
    }

    /** #1368: a role change after the decision must not rewrite the role it was given under. */
    @Test
    void aDecisionKeepsTheRoleTheReviewerHeldEvenAfterTheirRoleChanges() {
        stateService.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryRequestId, reviewerId, 1, 1, true, "ok"));

        var reviewer = userRepository.findById(reviewerId).orElseThrow();
        reviewer.setRole(UserRoleType.ANALYST);
        userRepository.save(reviewer);

        assertThat(stateService.listDecisions(queryRequestId).get(0).reviewerRoleName())
                .isEqualTo("REVIEWER");
        assertThat(lookupService.findDetailById(queryRequestId, organizationId).orElseThrow()
                .reviewDecisions().get(0).reviewer().roleName()).isEqualTo("REVIEWER");
    }

    /** #1368: no backfill — a decision older than the column shows the reviewer's role today. */
    @Test
    void aDecisionRecordedBeforeRolesWereStoredFallsBackToTheCurrentRole() {
        stateService.recordApprovalAndAdvance(new RecordApprovalCommand(
                queryRequestId, reviewerId, 1, 1, true, "ok"));
        jdbcTemplate.update("UPDATE review_decisions SET reviewer_role_name = NULL"
                + " WHERE query_request_id = ?", queryRequestId);

        assertThat(stateService.listDecisions(queryRequestId).get(0).reviewerRoleName()).isNull();
        assertThat(lookupService.findDetailById(queryRequestId, organizationId).orElseThrow()
                .reviewDecisions().get(0).reviewer().roleName()).isEqualTo("REVIEWER");
    }

    @Test
    void recordRejectionPersistsAndTransitionsToRejected() {
        var result = stateService.recordRejection(queryRequestId, reviewerId, 1, "no");

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.REJECTED);
        var query = queryRequestRepository.findById(queryRequestId).orElseThrow();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.REJECTED);
        var decisions = reviewDecisionRepository
                .findAllByQueryRequest_IdOrderByDecidedAtAsc(queryRequestId);
        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).getDecision()).isEqualTo(DecisionType.REJECTED);
    }

    @Test
    void recordChangesRequestedKeepsPendingReviewAndPersistsDecision() {
        var result = stateService.recordChangesRequested(queryRequestId, reviewerId, 1,
                "fix WHERE");

        assertThat(result.resultingStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        var query = queryRequestRepository.findById(queryRequestId).orElseThrow();
        assertThat(query.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
        var decisions = reviewDecisionRepository
                .findAllByQueryRequest_IdOrderByDecidedAtAsc(queryRequestId);
        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).getDecision()).isEqualTo(DecisionType.REQUESTED_CHANGES);
    }

    @Test
    void listDecisionsByQueryIdsReadsEachQuerysDecisionsFromTheDatabase() {
        stateService.recordChangesRequested(queryRequestId, reviewerId, 1, "fix WHERE");
        var withoutDecisions = UUID.randomUUID();

        var decisions = stateService.listDecisionsByQueryIds(
                java.util.List.of(queryRequestId, withoutDecisions));

        assertThat(decisions).containsOnlyKeys(queryRequestId);
        assertThat(decisions.get(queryRequestId)).singleElement().satisfies(decision -> {
            assertThat(decision.queryRequestId()).isEqualTo(queryRequestId);
            assertThat(decision.reviewerId()).isEqualTo(reviewerId);
            assertThat(decision.decision()).isEqualTo(DecisionType.REQUESTED_CHANGES);
            assertThat(decision.stage()).isEqualTo(1);
        });
    }

    @Test
    void transitionToWritesNextStatus() {
        // bring it back to PENDING_AI to test transition
        var query = queryRequestRepository.findById(queryRequestId).orElseThrow();
        query.setStatus(QueryStatus.PENDING_AI);
        queryRequestRepository.save(query);

        stateService.transitionTo(queryRequestId, QueryStatus.PENDING_AI,
                QueryStatus.PENDING_REVIEW);

        var loaded = queryRequestRepository.findById(queryRequestId).orElseThrow();
        assertThat(loaded.getStatus()).isEqualTo(QueryStatus.PENDING_REVIEW);
    }

    // #1382: the diff-lookup index held the full canonical SQL in a btree (2704-byte rows), so a
    // long statement's EXECUTED write failed after it had run. V209 indexes canonical_sql_hash.
    @Test
    void recordExecutionOutcomeStoresALongCanonicalSql() {
        markApproved(queryRequestId);
        var canonical = incompressibleText(5000);

        stateService.recordExecutionOutcome(executed(queryRequestId, canonical));

        var loaded = queryRequestRepository.findById(queryRequestId).orElseThrow();
        assertThat(loaded.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(loaded.getCanonicalSql()).isEqualTo(canonical);
    }

    // The Java hash must equal V209's backfill expression, or backfilled rows never link.
    @Test
    void canonicalSqlHashMatchesTheMigrationBackfillExpression() {
        markApproved(queryRequestId);
        var canonical = "SELECT * FROM \u00fcbersicht WHERE note = '\u65e5\u672c'";

        stateService.recordExecutionOutcome(executed(queryRequestId, canonical));

        var hashes = jdbcTemplate.queryForMap("""
                SELECT canonical_sql_hash AS stored,
                       encode(sha256(convert_to(canonical_sql, 'UTF8')), 'hex') AS backfill
                  FROM query_requests WHERE id = ?
                """, queryRequestId);
        assertThat(hashes.get("stored")).isNotNull().isEqualTo(hashes.get("backfill"));
    }

    @Test
    void findPreviousRunIdLinksALongCanonicalSql() {
        var canonical = incompressibleText(5000);
        markApproved(queryRequestId);
        stateService.recordExecutionOutcome(executed(queryRequestId, canonical));
        var secondRunId = newQuery(QueryStatus.APPROVED);

        var previous = lookupService.findPreviousRunId(submitter.getId(), datasource.getId(),
                canonical, secondRunId);

        assertThat(previous).contains(queryRequestId);
        assertThat(lookupService.findPreviousRunId(submitter.getId(), datasource.getId(),
                canonical.substring(1), secondRunId)).isEmpty();
    }

    // A row whose hash matches but whose text differs (a forged collision) must never link.
    @Test
    void findPreviousRunIdIgnoresAHashMatchWithDifferentText() {
        markApproved(queryRequestId);
        stateService.recordExecutionOutcome(executed(queryRequestId, "SELECT 2"));
        jdbcTemplate.update("UPDATE query_requests SET canonical_sql_hash = ? WHERE id = ?",
                CanonicalSqlHash.of("SELECT 1"), queryRequestId);
        var secondRunId = newQuery(QueryStatus.APPROVED);

        assertThat(lookupService.findPreviousRunId(submitter.getId(), datasource.getId(),
                "SELECT 1", secondRunId)).isEmpty();
    }

    private void markApproved(UUID id) {
        var query = queryRequestRepository.findById(id).orElseThrow();
        query.setStatus(QueryStatus.APPROVED);
        queryRequestRepository.save(query);
    }

    private UUID newQuery(QueryStatus status) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(status);
        queryRequestRepository.save(query);
        return query.getId();
    }

    private static RecordExecutionCommand executed(UUID id, String canonicalSql) {
        var now = Instant.now();
        return new RecordExecutionCommand(id, QueryStatus.EXECUTED, 1L, 5, null, now, now,
                canonicalSql, null);
    }

    // Random hex barely compresses, so the index sees close to the full length.
    private static String incompressibleText(int length) {
        var bytes = new byte[(length + 1) / 2];
        new Random(1382).nextBytes(bytes);
        return HexFormat.of().withUpperCase().formatHex(bytes).substring(0, length);
    }
}
