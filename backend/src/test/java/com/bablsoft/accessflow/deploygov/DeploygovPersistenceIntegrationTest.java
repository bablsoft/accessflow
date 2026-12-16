package com.bablsoft.accessflow.deploygov;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.DecisionType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.api.DeploymentRoutingAction;
import com.bablsoft.accessflow.deploygov.api.FreezeBehavior;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentEnvironmentVersionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentFreezeWindowEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineGroupPermissionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentPipelineUserPermissionEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentReviewDecisionEntity;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewStatus;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRollbackReviewEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRoutingPolicyEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentVersionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentFreezeWindowRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineGroupPermissionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineUserPermissionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestQueryRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRollbackReviewRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRoutingPolicyRepository;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.api.PromqlThresholdCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCheckKind;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.api.VerificationComparator;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentVerificationEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Validates that the V149–V156 (and V207, #1023; V210, #1030) migrations apply and every deploygov JPA entity maps to its table —
 * entity ↔ DDL parity under {@code ddl-auto=validate}, including the pg enum
 * {@code columnDefinition}s ({@code pipeline_provider}, {@code freeze_behavior},
 * {@code deployment_outcome}, and the shared {@code query_status} / {@code decision} /
 * {@code api_routing_action}), the jsonb / {@code smallint[]} / {@code text[]} / {@code TIME}
 * columns, the partial unique trigger-idempotency index, and the one-row-per-environment
 * version-tracking table (#741) — booting the full application context so the new module wires
 * cleanly.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DeploygovPersistenceIntegrationTest {

    @Autowired
    private DeploymentPipelineRepository pipelineRepository;
    @Autowired
    private DeploymentEnvironmentRepository environmentRepository;
    @Autowired
    private DeploymentFreezeWindowRepository freezeWindowRepository;
    @Autowired
    private DeploymentRequestRepository requestRepository;
    @Autowired
    private DeploymentReviewDecisionRepository decisionRepository;
    @Autowired
    private DeploymentRoutingPolicyRepository routingPolicyRepository;
    @Autowired
    private DeploymentPipelineUserPermissionRepository userPermissionRepository;
    @Autowired
    private DeploymentPipelineGroupPermissionRepository groupPermissionRepository;
    @Autowired
    private DeploymentRollbackReviewRepository rollbackReviewRepository;
    @Autowired
    private DeploymentEnvironmentVersionRepository environmentVersionRepository;
    @Autowired
    private DeploymentVerificationRepository verificationRepository;
    @Autowired
    private DeploymentRequestQueryRepository requestQueryRepository;
    @Autowired
    private DeploymentVerificationConfigCodec verificationCodec;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private DeploymentPipelineEntity newPipeline() {
        var pipeline = new DeploymentPipelineEntity();
        pipeline.setId(UUID.randomUUID());
        pipeline.setOrganizationId(UUID.randomUUID());
        pipeline.setName("payments-api-" + UUID.randomUUID());
        pipeline.setProvider(PipelineProvider.GITHUB_ACTIONS);
        pipeline.setRepositoryUrl("https://github.com/acme/payments-api");
        pipeline.setProjectRef("acme/payments-api");
        return pipelineRepository.saveAndFlush(pipeline);
    }

    private DeploymentEnvironmentEntity newEnvironment(UUID pipelineId, String name) {
        return newEnvironment(pipelineId, name, 1);
    }

    /** V177 makes (pipeline, sort_order) unique, so a second environment needs its own position. */
    private DeploymentEnvironmentEntity newEnvironment(UUID pipelineId, String name, int sortOrder) {
        var environment = new DeploymentEnvironmentEntity();
        environment.setId(UUID.randomUUID());
        environment.setPipelineId(pipelineId);
        environment.setName(name);
        environment.setSortOrder(sortOrder);
        return environmentRepository.saveAndFlush(environment);
    }

    private DeploymentRequestEntity newRequest(UUID pipelineId, UUID environmentId, String version,
                                               String externalRunId) {
        var request = new DeploymentRequestEntity();
        request.setId(UUID.randomUUID());
        request.setPipelineId(pipelineId);
        request.setEnvironmentId(environmentId);
        request.setOrganizationId(UUID.randomUUID());
        request.setSubmittedBy(UUID.randomUUID());
        request.setVersion(version);
        request.setExternalRunId(externalRunId);
        return request;
    }

    @Test
    void persistsAndReloadsPipelineWithEnvironment() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");
        environment.setRequiredApprovals(2);
        environment.setAllowBreakGlass(true);
        environmentRepository.saveAndFlush(environment);

        var reloadedPipeline = pipelineRepository.findById(pipeline.getId()).orElseThrow();
        assertThat(reloadedPipeline.getProvider()).isEqualTo(PipelineProvider.GITHUB_ACTIONS);
        assertThat(reloadedPipeline.isAiAnalysisEnabled()).isTrue();
        assertThat(reloadedPipeline.isActive()).isTrue();

        var reloadedEnvironment = environmentRepository.findById(environment.getId()).orElseThrow();
        assertThat(reloadedEnvironment.getPipelineId()).isEqualTo(pipeline.getId());
        assertThat(reloadedEnvironment.getRequiredApprovals()).isEqualTo(2);
        assertThat(reloadedEnvironment.isRequireReview()).isTrue();
        assertThat(reloadedEnvironment.isAllowBreakGlass()).isTrue();
    }

    @Test
    void environmentTagsRoundTripAsATextArray() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "prod-acme");
        environment.setTags(new String[]{"acme", "eu"});
        environmentRepository.saveAndFlush(environment);

        var reloaded = environmentRepository.findById(environment.getId()).orElseThrow();
        assertThat(reloaded.getTags()).containsExactly("acme", "eu");

        var untagged = environmentRepository
                .findById(newEnvironment(pipeline.getId(), "staging", 0).getId()).orElseThrow();
        assertThat(untagged.getTags()).isEmpty();
    }

    @Test
    void environmentDatasourceBindingRoundTripsAndSortOrderIsUniquePerPipeline() {
        var pipeline = newPipeline();
        var datasourceId = UUID.randomUUID();
        var bound = newEnvironment(pipeline.getId(), "production", 1);
        bound.setDatasourceId(datasourceId);
        environmentRepository.saveAndFlush(bound);

        assertThat(environmentRepository.findById(bound.getId()).orElseThrow().getDatasourceId())
                .isEqualTo(datasourceId);
        assertThat(environmentRepository.findMaxSortOrderByPipelineId(pipeline.getId())).isEqualTo(1);
        assertThat(environmentRepository.findMaxSortOrderByPipelineId(UUID.randomUUID())).isNull();
        assertThat(environmentRepository.existsByPipelineIdAndSortOrder(pipeline.getId(), 1)).isTrue();
        assertThat(environmentRepository.existsByPipelineIdAndSortOrderAndIdNot(
                pipeline.getId(), 1, bound.getId())).isFalse();

        // V177: a sibling on the same ladder position is refused by the database itself. Pinned as
        // the exact type + cause message the admin service's race translation keys on: Hibernate's
        // translator yields the plain DataIntegrityViolationException (never DuplicateKeyException),
        // and the constraint name rides on the most specific cause.
        assertThatThrownBy(() -> newEnvironment(pipeline.getId(), "staging", 1))
                .isExactlyInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(((DataIntegrityViolationException) ex)
                        .getMostSpecificCause().getMessage())
                        .contains("uq_deployment_environments_pipeline_sort_order"));
        // Another pipeline may reuse the position freely.
        assertThat(newEnvironment(newPipeline().getId(), "staging", 1).getSortOrder()).isEqualTo(1);
    }

    @Test
    void persistsAndReloadsEnvironmentVersionRow() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");

        var row = new DeploymentEnvironmentVersionEntity();
        row.setId(UUID.randomUUID());
        row.setOrganizationId(pipeline.getOrganizationId());
        row.setPipelineId(pipeline.getId());
        row.setEnvironmentId(environment.getId());
        row.setCurrentVersion("2.4.1");
        row.setCurrentRequestId(UUID.randomUUID());
        row.setDeployedAt(Instant.parse("2026-08-24T12:00:00Z"));
        row.setPreviousVersion("2.4.0");
        row.setPreviousRequestId(UUID.randomUUID());
        row.setPreviousDeployedAt(Instant.parse("2026-08-20T09:00:00Z"));
        row.setLastOutcome(DeploymentOutcome.SUCCEEDED);
        environmentVersionRepository.saveAndFlush(row);

        var reloaded = environmentVersionRepository.findByEnvironmentId(environment.getId())
                .orElseThrow();
        assertThat(reloaded.getCurrentVersion()).isEqualTo("2.4.1");
        assertThat(reloaded.getPreviousVersion()).isEqualTo("2.4.0");
        assertThat(reloaded.getLastOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
        assertThat(reloaded.getUpdatedAt()).isNotNull();
        assertThat(reloaded.getVersionLock()).isZero();
        assertThat(environmentVersionRepository.findByPipelineId(pipeline.getId())).hasSize(1);

        // All projection fields are nullable — the post-double-rollback "unknown" shape persists.
        reloaded.setCurrentVersion(null);
        reloaded.setCurrentRequestId(null);
        reloaded.setDeployedAt(null);
        reloaded.setPreviousVersion(null);
        reloaded.setPreviousRequestId(null);
        reloaded.setPreviousDeployedAt(null);
        reloaded.setLastOutcome(DeploymentOutcome.ROLLED_BACK);
        environmentVersionRepository.saveAndFlush(reloaded);
        assertThat(environmentVersionRepository.findByEnvironmentId(environment.getId())
                .orElseThrow().getCurrentVersion()).isNull();
    }

    @Test
    void environmentVersionRowIsUniquePerEnvironmentAndCascadesWithIt() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");

        var row = new DeploymentEnvironmentVersionEntity();
        row.setId(UUID.randomUUID());
        row.setOrganizationId(pipeline.getOrganizationId());
        row.setPipelineId(pipeline.getId());
        row.setEnvironmentId(environment.getId());
        environmentVersionRepository.saveAndFlush(row);

        var duplicate = new DeploymentEnvironmentVersionEntity();
        duplicate.setId(UUID.randomUUID());
        duplicate.setOrganizationId(pipeline.getOrganizationId());
        duplicate.setPipelineId(pipeline.getId());
        duplicate.setEnvironmentId(environment.getId());
        assertThatThrownBy(() -> environmentVersionRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);

        // The FK is ON DELETE CASCADE: the projection row goes with its environment.
        jdbcTemplate.update("DELETE FROM deployment_environments WHERE id = ?",
                environment.getId());
        assertThat(environmentVersionRepository.findByEnvironmentId(environment.getId())).isEmpty();
    }

    @Test
    void persistsAndReloadsOneOffAndRecurringFreezeWindows() {
        var pipeline = newPipeline();

        var oneOff = new DeploymentFreezeWindowEntity();
        oneOff.setId(UUID.randomUUID());
        oneOff.setOrganizationId(pipeline.getOrganizationId());
        oneOff.setPipelineId(pipeline.getId());
        oneOff.setStartsAt(Instant.parse("2026-12-24T00:00:00Z"));
        oneOff.setEndsAt(Instant.parse("2027-01-02T00:00:00Z"));
        oneOff.setBehavior(FreezeBehavior.REJECT);
        oneOff.setReason("holiday freeze");
        freezeWindowRepository.saveAndFlush(oneOff);

        var recurring = new DeploymentFreezeWindowEntity();
        recurring.setId(UUID.randomUUID());
        recurring.setOrganizationId(pipeline.getOrganizationId());
        recurring.setDaysOfWeek(new short[]{5, 6, 7});
        recurring.setStartTime(LocalTime.of(18, 0));
        recurring.setEndTime(LocalTime.of(23, 59));
        recurring.setTimezone("Europe/Berlin");
        recurring.setBehavior(FreezeBehavior.HOLD);
        freezeWindowRepository.saveAndFlush(recurring);

        var reloadedOneOff = freezeWindowRepository.findById(oneOff.getId()).orElseThrow();
        assertThat(reloadedOneOff.getBehavior()).isEqualTo(FreezeBehavior.REJECT);
        assertThat(reloadedOneOff.getStartsAt()).isEqualTo(Instant.parse("2026-12-24T00:00:00Z"));
        assertThat(reloadedOneOff.getDaysOfWeek()).isNull();

        var reloadedRecurring = freezeWindowRepository.findById(recurring.getId()).orElseThrow();
        assertThat(reloadedRecurring.getBehavior()).isEqualTo(FreezeBehavior.HOLD);
        assertThat(reloadedRecurring.getDaysOfWeek()).containsExactly((short) 5, (short) 6, (short) 7);
        assertThat(reloadedRecurring.getStartTime()).isEqualTo(LocalTime.of(18, 0));
        assertThat(reloadedRecurring.getEndTime()).isEqualTo(LocalTime.of(23, 59));
        assertThat(reloadedRecurring.getTimezone()).isEqualTo("Europe/Berlin");
    }

    @Test
    void freezeWindowShapeCheckRejectsMixedShape() {
        var mixed = new DeploymentFreezeWindowEntity();
        mixed.setId(UUID.randomUUID());
        mixed.setOrganizationId(UUID.randomUUID());
        mixed.setStartsAt(Instant.now());
        mixed.setBehavior(FreezeBehavior.HOLD);

        assertThatThrownBy(() -> freezeWindowRepository.saveAndFlush(mixed))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void persistsAndReloadsRequestWithEnumsJsonbAndOutcome() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "staging");

        var request = newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-1");
        request.setMetadata("{\"changelog\":\"fix rounding\"}");
        request.setStatus(QueryStatus.EXECUTED);
        request.setOutcome(DeploymentOutcome.ROLLED_BACK);
        request.setOutcomeReportedAt(Instant.parse("2026-08-03T09:00:00Z"));
        request.setOutcomeDetail("smoke tests failed");
        requestRepository.saveAndFlush(request);

        var reloaded = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(reloaded.getOutcome()).isEqualTo(DeploymentOutcome.ROLLED_BACK);
        assertThat(reloaded.getMetadata()).contains("fix rounding");
        assertThat(reloaded.getVersion()).isEqualTo("2.4.1");
        assertThat(reloaded.getVersionLock()).isZero();
    }

    @Test
    void gateLookupReturnsRequestsNewestFirst() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");

        var first = newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-a");
        first.setCreatedAt(Instant.parse("2026-08-01T10:00:00Z"));
        requestRepository.saveAndFlush(first);
        var second = newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-b");
        second.setCreatedAt(Instant.parse("2026-08-02T10:00:00Z"));
        requestRepository.saveAndFlush(second);
        var otherVersion = newRequest(pipeline.getId(), environment.getId(), "2.4.2", "run-c");
        requestRepository.saveAndFlush(otherVersion);

        var found = requestRepository.findByPipelineIdAndEnvironmentIdAndVersionOrderByCreatedAtDesc(
                pipeline.getId(), environment.getId(), "2.4.1");

        assertThat(found).extracting(DeploymentRequestEntity::getId)
                .containsExactly(second.getId(), first.getId());
    }

    @Test
    void triggerIdempotencyIndexRejectsDuplicateExternalRunButAllowsNulls() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");

        requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-42"));
        assertThatThrownBy(() -> requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-42")))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Partial index: rows without an external run id are never deduplicated.
        requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "2.4.1", null));
        requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "2.4.1", null));
    }

    @Test
    void recordsDecisionsAndCountsApprovalsPerStage() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");
        var request = requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-7"));

        var approve = new DeploymentReviewDecisionEntity();
        approve.setId(UUID.randomUUID());
        approve.setDeploymentRequestId(request.getId());
        approve.setReviewerId(UUID.randomUUID());
        approve.setDecision(DecisionType.APPROVED);
        approve.setComment("lgtm");
        decisionRepository.saveAndFlush(approve);

        var reject = new DeploymentReviewDecisionEntity();
        reject.setId(UUID.randomUUID());
        reject.setDeploymentRequestId(request.getId());
        reject.setReviewerId(UUID.randomUUID());
        reject.setDecision(DecisionType.REJECTED);
        decisionRepository.saveAndFlush(reject);

        assertThat(decisionRepository.countByDeploymentRequestIdAndStageAndDecision(
                request.getId(), 1, DecisionType.APPROVED)).isEqualTo(1);
        assertThat(decisionRepository.countByDeploymentRequestIdAndStageAndDecision(
                request.getId(), 2, DecisionType.APPROVED)).isZero();
        assertThat(decisionRepository.findByDeploymentRequestIdOrderByStageAscDecidedAtAsc(
                request.getId())).hasSize(2);
    }

    @Test
    void persistsAndReloadsRoutingPolicy() {
        var policy = new DeploymentRoutingPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(UUID.randomUUID());
        policy.setName("auto-approve dev");
        policy.setConditions("{\"environment\":\"dev\"}");
        policy.setAction(DeploymentRoutingAction.AUTO_APPROVE);
        routingPolicyRepository.saveAndFlush(policy);

        var reloaded = routingPolicyRepository.findById(policy.getId()).orElseThrow();
        assertThat(reloaded.getAction()).isEqualTo(DeploymentRoutingAction.AUTO_APPROVE);
        assertThat(reloaded.getConditions()).contains("dev");
        assertThat(reloaded.getPriority()).isEqualTo(100);
        assertThat(reloaded.isEnabled()).isTrue();
    }

    @Test
    void routingPolicyPriorityIsUniquePerOrganization() {
        var organizationId = UUID.randomUUID();
        routingPolicyRepository.saveAndFlush(newRoutingPolicy(organizationId, 10));

        // V152: a second policy on the same priority is refused by the database itself. Pinned as
        // the exact type + cause message DefaultDeploymentRoutingPolicyService's race translation
        // keys on: Hibernate's translator yields the plain DataIntegrityViolationException (never
        // DuplicateKeyException), and the index name rides on the most specific cause.
        assertThatThrownBy(() -> routingPolicyRepository.saveAndFlush(
                newRoutingPolicy(organizationId, 10)))
                .isExactlyInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(((DataIntegrityViolationException) ex)
                        .getMostSpecificCause().getMessage())
                        .contains("uq_deployment_routing_policies_org_priority"));
        // Another organization may reuse the priority freely.
        routingPolicyRepository.saveAndFlush(newRoutingPolicy(UUID.randomUUID(), 10));
    }

    private static DeploymentRoutingPolicyEntity newRoutingPolicy(UUID organizationId, int priority) {
        var policy = new DeploymentRoutingPolicyEntity();
        policy.setId(UUID.randomUUID());
        policy.setOrganizationId(organizationId);
        policy.setName("policy " + priority);
        policy.setConditions("{}");
        policy.setAction(DeploymentRoutingAction.AUTO_APPROVE);
        policy.setPriority(priority);
        return policy;
    }

    @Test
    void persistsAndReloadsUserAndGroupPermissions() {
        var pipeline = newPipeline();

        var userGrant = new DeploymentPipelineUserPermissionEntity();
        userGrant.setId(UUID.randomUUID());
        userGrant.setPipelineId(pipeline.getId());
        userGrant.setUserId(UUID.randomUUID());
        userGrant.setCanTrigger(true);
        userGrant.setExpiresAt(Instant.parse("2027-01-01T00:00:00Z"));
        userGrant.setCreatedBy(UUID.randomUUID());
        userPermissionRepository.saveAndFlush(userGrant);

        var reloadedUserGrant = userPermissionRepository.findById(userGrant.getId()).orElseThrow();
        assertThat(reloadedUserGrant.isCanTrigger()).isTrue();
        assertThat(reloadedUserGrant.isCanBreakGlass()).isFalse();
        assertThat(reloadedUserGrant.getExpiresAt()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));

        // The group table keeps its V111-template FKs, so the org / group / creator must be real rows.
        var organizationId = UUID.randomUUID();
        var groupId = UUID.randomUUID();
        var creatorId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO organizations (id, name, slug) VALUES (?, ?, ?)",
                organizationId, "deploygov-it-org", "deploygov-it-" + organizationId);
        jdbcTemplate.update(
                "INSERT INTO users (id, organization_id, email) VALUES (?, ?, ?)",
                creatorId, organizationId, creatorId + "@example.com");
        jdbcTemplate.update(
                "INSERT INTO user_groups (id, organization_id, name) VALUES (?, ?, ?)",
                groupId, organizationId, "deploygov-it-group");

        var groupGrant = new DeploymentPipelineGroupPermissionEntity();
        groupGrant.setId(UUID.randomUUID());
        groupGrant.setOrganizationId(organizationId);
        groupGrant.setPipelineId(pipeline.getId());
        groupGrant.setGroupId(groupId);
        groupGrant.setCanBreakGlass(true);
        groupGrant.setCreatedBy(creatorId);
        groupPermissionRepository.saveAndFlush(groupGrant);

        var reloadedGroupGrant = groupPermissionRepository.findById(groupGrant.getId()).orElseThrow();
        assertThat(reloadedGroupGrant.isCanTrigger()).isFalse();
        assertThat(reloadedGroupGrant.isCanBreakGlass()).isTrue();
        assertThat(reloadedGroupGrant.getVersion()).isZero();
    }

    @Test
    void persistsAndReloadsRollbackReviewAndEnforcesOnePerRequest() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");
        var request = newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-rb");
        request.setStatus(QueryStatus.EXECUTED);
        requestRepository.saveAndFlush(request);

        var review = new DeploymentRollbackReviewEntity();
        review.setId(UUID.randomUUID());
        review.setDeploymentRequestId(request.getId());
        review.setOrganizationId(request.getOrganizationId());
        review.setPipelineId(pipeline.getId());
        review.setEnvironmentId(environment.getId());
        review.setSubmittedBy(request.getSubmittedBy());
        review.setOutcomeDetail("smoke tests failed");
        rollbackReviewRepository.saveAndFlush(review);

        var reloaded = rollbackReviewRepository.findById(review.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(DeploymentRollbackReviewStatus.PENDING_REVIEW);
        assertThat(reloaded.getOutcomeDetail()).isEqualTo("smoke tests failed");
        assertThat(reloaded.getVersionLock()).isZero();
        assertThat(reloaded.getCreatedAt()).isNotNull();

        reloaded.setStatus(DeploymentRollbackReviewStatus.REVIEWED);
        reloaded.setReviewedBy(UUID.randomUUID());
        reloaded.setReviewedAt(Instant.parse("2026-08-03T09:00:00Z"));
        rollbackReviewRepository.saveAndFlush(reloaded);
        assertThat(rollbackReviewRepository.findById(review.getId()).orElseThrow().getStatus())
                .isEqualTo(DeploymentRollbackReviewStatus.REVIEWED);

        // UNIQUE deployment_request_id — the idempotency backstop for a repeated ROLLED_BACK report.
        var duplicate = new DeploymentRollbackReviewEntity();
        duplicate.setId(UUID.randomUUID());
        duplicate.setDeploymentRequestId(request.getId());
        duplicate.setOrganizationId(request.getOrganizationId());
        duplicate.setPipelineId(pipeline.getId());
        duplicate.setEnvironmentId(environment.getId());
        duplicate.setSubmittedBy(request.getSubmittedBy());
        assertThatThrownBy(() -> rollbackReviewRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void persistsVerificationConfigRunningRequestAndSamplesThatCascadeWithTheRequest() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");
        var config = new DeploymentVerificationConfig(Duration.ofMinutes(15), Duration.ofMinutes(1), 3,
                List.of(new HttpHealthCheck("health", "https://svc.example.com/healthz", 200, "ok"),
                        new PromqlThresholdCheck("error-rate", "https://prom.example.com",
                                "sum(rate(http_errors_total[5m]))", VerificationComparator.LT, 0.05,
                                true)));
        environment.setVerification(verificationCodec.toJson(config));
        environmentRepository.saveAndFlush(environment);

        var pending = newRequest(pipeline.getId(), environment.getId(), "2.4.0", "run-v0");
        requestRepository.saveAndFlush(pending);
        assertThat(requestRepository.findById(pending.getId()).orElseThrow().getVerificationStatus())
                .isEqualTo(VerificationStatus.PENDING);

        var request = newRequest(pipeline.getId(), environment.getId(), "2.4.1", "run-v1");
        request.setStatus(QueryStatus.EXECUTED);
        request.setVerificationStatus(VerificationStatus.RUNNING);
        request.setVerificationConfig(environment.getVerification());
        request.setVerificationStartedAt(Instant.parse("2026-11-01T10:00:00Z"));
        request.setLastVerifiedAt(Instant.parse("2026-11-01T10:01:00Z"));
        request.setVerificationDetail("sampling");
        requestRepository.saveAndFlush(request);

        var first = sample(request, "health", VerificationCheckKind.HTTP_HEALTH,
                Instant.parse("2026-11-01T10:01:00Z"), true, "200");
        var second = sample(request, "error-rate", VerificationCheckKind.PROMQL_THRESHOLD,
                Instant.parse("2026-11-01T10:00:30Z"), false, "0.2");
        verificationRepository.saveAndFlush(first);
        verificationRepository.saveAndFlush(second);

        var reloadedEnvironment = environmentRepository.findById(environment.getId()).orElseThrow();
        assertThat(verificationCodec.fromJson(reloadedEnvironment.getVerification())).isEqualTo(config);

        var reloaded = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(reloaded.getVerificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        assertThat(verificationCodec.fromJson(reloaded.getVerificationConfig())).isEqualTo(config);
        assertThat(reloaded.getVerificationStartedAt()).isEqualTo(Instant.parse("2026-11-01T10:00:00Z"));
        assertThat(reloaded.getLastVerifiedAt()).isEqualTo(Instant.parse("2026-11-01T10:01:00Z"));
        assertThat(reloaded.getVerificationFinishedAt()).isNull();
        assertThat(reloaded.getVerificationDetail()).isEqualTo("sampling");

        var samples = verificationRepository.findByDeploymentRequestIdOrderBySampledAtAsc(request.getId());
        assertThat(samples).extracting(DeploymentVerificationEntity::getCheckName)
                .containsExactly("error-rate", "health");
        assertThat(samples).extracting(DeploymentVerificationEntity::getCheckKind)
                .containsExactly(VerificationCheckKind.PROMQL_THRESHOLD, VerificationCheckKind.HTTP_HEALTH);
        assertThat(samples.get(0).getObservedValue()).isEqualTo("0.2");
        assertThat(verificationRepository.countByDeploymentRequestIdAndSourceAndCheckNameAndPassedFalse(
                request.getId(), VerificationSampleSource.JOB, "error-rate")).isEqualTo(1);
        assertThat(verificationRepository.countByDeploymentRequestIdAndSourceAndCheckNameAndPassedFalse(
                request.getId(), VerificationSampleSource.JOB, "health")).isZero();
        assertThat(samples).extracting(DeploymentVerificationEntity::getSource)
                .containsOnly(VerificationSampleSource.JOB);

        // #1331: a pipeline-pushed sample has no kind, carries a step key unique per request, and
        // is counted apart from a scheduled check that shares its name.
        var pushed = pushedSample(request, "error-rate", "canary-1", false);
        verificationRepository.saveAndFlush(pushed);
        var stored = verificationRepository.findByDeploymentRequestIdAndStepKey(request.getId(),
                "canary-1").orElseThrow();
        assertThat(stored.getSource()).isEqualTo(VerificationSampleSource.PIPELINE);
        assertThat(stored.getCheckKind()).isNull();
        assertThat(verificationRepository.countByDeploymentRequestIdAndSourceAndCheckNameAndPassedFalse(
                request.getId(), VerificationSampleSource.JOB, "error-rate")).isEqualTo(1);
        assertThat(verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(
                request.getId(), VerificationSampleSource.PIPELINE)).isEqualTo(1);
        assertThatThrownBy(() -> verificationRepository.saveAndFlush(
                pushedSample(request, "pipeline", "canary-1", true)))
                .isInstanceOf(DataIntegrityViolationException.class);
        // The same step key on another request is a different step.
        verificationRepository.saveAndFlush(pushedSample(pending, "pipeline", "canary-1", true));
        assertThatThrownBy(() -> verificationRepository.saveAndFlush(
                pushedSample(request, "pipeline", null, true)))
                .isInstanceOf(DataIntegrityViolationException.class);
        var pushedWithKind = pushedSample(request, "pipeline", "canary-kind", true);
        pushedWithKind.setCheckKind(VerificationCheckKind.HTTP_HEALTH);
        assertThatThrownBy(() -> verificationRepository.saveAndFlush(pushedWithKind))
                .isInstanceOf(DataIntegrityViolationException.class);
        var kindlessJobSample = sample(request, "health", null,
                Instant.parse("2026-11-01T10:02:00Z"), true, "200");
        assertThatThrownBy(() -> verificationRepository.saveAndFlush(kindlessJobSample))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbcTemplate.update("DELETE FROM deployment_requests WHERE id = ?", request.getId());
        assertThat(verificationRepository.findByDeploymentRequestIdOrderBySampledAtAsc(request.getId()))
                .isEmpty();
    }

    @Test
    void persistsLinkedQueriesInSequenceOrderEnforcesUniquenessAndCascadesWithTheRequest() {
        var pipeline = newPipeline();
        var environment = newEnvironment(pipeline.getId(), "production");
        var request = requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "3.1.0", "run-links"));
        var other = requestRepository.saveAndFlush(
                newRequest(pipeline.getId(), environment.getId(), "3.1.1", "run-links-2"));
        var firstQuery = UUID.randomUUID();
        var secondQuery = UUID.randomUUID();

        // Saved out of order: the finders, not insertion order, decide the sequence.
        var second = requestQueryRepository.saveAndFlush(link(request, secondQuery, 2,
                Instant.parse("2026-12-01T10:00:00Z")));
        var first = requestQueryRepository.saveAndFlush(link(request, firstQuery, 1,
                Instant.parse("2026-12-01T10:00:00Z")));
        var later = requestQueryRepository.saveAndFlush(link(other, firstQuery, 1,
                Instant.parse("2026-12-02T10:00:00Z")));

        var reloaded = requestQueryRepository
                .findByDeploymentRequestIdOrderBySequenceOrderAsc(request.getId());
        assertThat(reloaded).extracting(DeploymentRequestQueryEntity::getId)
                .containsExactly(first.getId(), second.getId());
        assertThat(reloaded.getFirst().getQueryRequestId()).isEqualTo(firstQuery);
        assertThat(reloaded.getFirst().getOrganizationId()).isEqualTo(request.getOrganizationId());
        assertThat(reloaded.getFirst().getSequenceOrder()).isEqualTo(1);
        assertThat(reloaded.getFirst().getCreatedAt()).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"));
        assertThat(requestQueryRepository.findQueryRequestIdsByDeploymentRequestId(request.getId()))
                .containsExactly(firstQuery, secondQuery);
        assertThat(requestQueryRepository.countByDeploymentRequestId(request.getId())).isEqualTo(2);
        assertThat(requestQueryRepository.countByDeploymentRequestId(UUID.randomUUID())).isZero();
        // The same query may ship in several deployment requests; newest link first.
        assertThat(requestQueryRepository.findByQueryRequestIdOrderByCreatedAtDesc(firstQuery))
                .extracting(DeploymentRequestQueryEntity::getId)
                .containsExactly(later.getId(), first.getId());

        var duplicatePair = link(request, firstQuery, 3, Instant.now());
        assertThatThrownBy(() -> requestQueryRepository.saveAndFlush(duplicatePair))
                .isExactlyInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(((DataIntegrityViolationException) ex)
                        .getMostSpecificCause().getMessage())
                        .contains("uq_deployment_request_queries_pair"));
        var duplicateSequence = link(request, UUID.randomUUID(), 2, Instant.now());
        assertThatThrownBy(() -> requestQueryRepository.saveAndFlush(duplicateSequence))
                .isExactlyInstanceOf(DataIntegrityViolationException.class)
                .satisfies(ex -> assertThat(((DataIntegrityViolationException) ex)
                        .getMostSpecificCause().getMessage())
                        .contains("uq_deployment_request_queries_seq"));

        jdbcTemplate.update("DELETE FROM deployment_requests WHERE id = ?", request.getId());
        assertThat(requestQueryRepository
                .findByDeploymentRequestIdOrderBySequenceOrderAsc(request.getId())).isEmpty();
        assertThat(requestQueryRepository.findByQueryRequestIdOrderByCreatedAtDesc(firstQuery))
                .extracting(DeploymentRequestQueryEntity::getId).containsExactly(later.getId());
        jdbcTemplate.update("DELETE FROM deployment_requests WHERE id = ?", other.getId());
    }

    private static DeploymentRequestQueryEntity link(DeploymentRequestEntity request,
                                                     UUID queryRequestId, int sequenceOrder,
                                                     Instant createdAt) {
        var link = new DeploymentRequestQueryEntity();
        link.setId(UUID.randomUUID());
        link.setDeploymentRequestId(request.getId());
        link.setQueryRequestId(queryRequestId);
        link.setOrganizationId(request.getOrganizationId());
        link.setSequenceOrder(sequenceOrder);
        link.setCreatedAt(createdAt);
        return link;
    }

    private static DeploymentVerificationEntity pushedSample(DeploymentRequestEntity request,
                                                             String checkName, String stepKey,
                                                             boolean passed) {
        var sample = sample(request, checkName, null, Instant.parse("2026-11-01T10:03:00Z"),
                passed, "step");
        sample.setSource(VerificationSampleSource.PIPELINE);
        sample.setStepKey(stepKey);
        return sample;
    }

    private static DeploymentVerificationEntity sample(DeploymentRequestEntity request, String checkName,
                                                       VerificationCheckKind kind, Instant sampledAt,
                                                       boolean passed, String observedValue) {
        var sample = new DeploymentVerificationEntity();
        sample.setId(UUID.randomUUID());
        sample.setDeploymentRequestId(request.getId());
        sample.setOrganizationId(request.getOrganizationId());
        sample.setCheckName(checkName);
        sample.setCheckKind(kind);
        sample.setSampledAt(sampledAt);
        sample.setPassed(passed);
        sample.setObservedValue(observedValue);
        sample.setDetail(passed ? null : "above threshold");
        return sample;
    }
}
