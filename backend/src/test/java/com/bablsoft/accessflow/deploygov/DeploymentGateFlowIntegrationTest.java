package com.bablsoft.accessflow.deploygov;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.Permission;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentEnvironmentCommand;
import com.bablsoft.accessflow.deploygov.api.CreateDeploymentPipelineCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentGateService;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcome;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcomeConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentOutcomeService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPermissionService;
import com.bablsoft.accessflow.deploygov.api.DeploymentPipelineAdminService;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestService;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewService;
import com.bablsoft.accessflow.deploygov.api.DeploymentReviewService.ReviewerContext;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewService;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewSelfAcknowledgeException;
import com.bablsoft.accessflow.deploygov.api.DeploymentRollbackReviewStatus;
import com.bablsoft.accessflow.deploygov.api.GrantDeploymentPermissionCommand;
import com.bablsoft.accessflow.deploygov.api.PipelineProvider;
import com.bablsoft.accessflow.deploygov.api.SubmitDeploymentRequestCommand;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.api.SubmitVerificationSampleCommand;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleService.SubmitResult;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationNotRunningException;
import com.bablsoft.accessflow.deploygov.events.DeploymentOutcomeReportedEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentReleasableEvent;
import com.bablsoft.accessflow.deploygov.events.DeploymentVerificationFailedEvent;
import com.bablsoft.accessflow.deploygov.internal.DefaultDeploymentGateService;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentEnvironmentVersionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentPipelineUserPermissionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentReviewDecisionRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRollbackReviewRepository;
import com.bablsoft.accessflow.deploygov.internal.scheduled.DeploymentVerificationJob;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The #693 machine contract end-to-end against Postgres: trigger → approve → gate releasable →
 * confirm-execution → outcome, plus the deferred-release announcement and the rollback follow-up
 * review. Events are asserted through plain {@code @EventListener}s registered by the test —
 * {@code @ApplicationModuleListener} is AFTER_COMMIT and would silently skip.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DeploymentGateFlowIntegrationTest {

    @TestConfiguration
    static class EventProbe {
        final List<DeploymentOutcomeReportedEvent> outcomeEvents = new CopyOnWriteArrayList<>();
        final List<DeploymentReleasableEvent> releasableEvents = new CopyOnWriteArrayList<>();
        final List<DeploymentVerificationFailedEvent> verificationFailedEvents =
                new CopyOnWriteArrayList<>();

        @EventListener
        void onVerificationFailed(DeploymentVerificationFailedEvent event) {
            verificationFailedEvents.add(event);
        }

        @EventListener
        void onOutcome(DeploymentOutcomeReportedEvent event) {
            outcomeEvents.add(event);
        }

        @EventListener
        void onReleasable(DeploymentReleasableEvent event) {
            releasableEvents.add(event);
        }
    }

    @Autowired DeploymentRequestService requestService;
    @Autowired DeploymentReviewService reviewService;
    @Autowired DeploymentGateService gateService;
    @Autowired DeploymentOutcomeService outcomeService;
    @Autowired DeploymentRollbackReviewService rollbackReviewService;
    @Autowired DefaultDeploymentGateService defaultGateService;
    @Autowired DeploymentPipelineAdminService pipelineService;
    @Autowired DeploymentPermissionService permissionService;
    @Autowired DeploymentRequestRepository requestRepository;
    @Autowired DeploymentReviewDecisionRepository decisionRepository;
    @Autowired DeploymentRollbackReviewRepository rollbackReviewRepository;
    @Autowired DeploymentPipelineUserPermissionRepository userPermissionRepository;
    @Autowired DeploymentEnvironmentRepository environmentRepository;
    @Autowired DeploymentEnvironmentVersionRepository environmentVersionRepository;
    @Autowired DeploymentPipelineRepository pipelineRepository;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EventProbe probe;
    @Autowired DeploymentVerificationJob verificationJob;
    @Autowired DeploymentVerificationSampleService sampleService;

    @BeforeEach
    void resetProbe() {
        probe.outcomeEvents.clear();
        probe.releasableEvents.clear();
        probe.verificationFailedEvents.clear();
    }

    @AfterEach
    void cleanup() {
        rollbackReviewRepository.deleteAll();
        decisionRepository.deleteAll();
        requestRepository.deleteAll();
        userPermissionRepository.deleteAll();
        environmentRepository.deleteAll();
        pipelineRepository.deleteAll();
        // Defensive: other integration tests sharing the container may have left group grants and
        // user groups whose real FKs (created_by → users, organization_id → organizations) would
        // block the blanket user/org wipe below.
        jdbcTemplate.update("DELETE FROM deployment_pipeline_group_permissions");
        jdbcTemplate.update("DELETE FROM user_group_memberships");
        jdbcTemplate.update("DELETE FROM user_groups");
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void triggerApproveGateConfirmAndReportEndToEnd() {
        var fixture = fixture();
        var requestId = submitToPendingReview(fixture);

        // Not yet releasable: still pending review.
        var pending = gateService.gate(fixture.pipelineName(), "production", "2.4.1",
                fixture.orgId(), fixture.userId(), Set.of());
        assertThat(pending.releasable()).isFalse();
        assertThat(pending.status()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(pending.grantedApprovals()).isZero();

        // One approval satisfies the environment's quorum of 1.
        var reviewer = saveUser(organizationRepository.findById(fixture.orgId()).orElseThrow());
        reviewService.approve(requestId, new ReviewerContext(reviewer.getId(), fixture.orgId(),
                "ANALYST", Set.of(Permission.DEPLOYMENT_REVIEW)), "lgtm");

        var approved = gateService.gate(fixture.pipelineName(), "production", "2.4.1",
                fixture.orgId(), fixture.userId(), Set.of());
        assertThat(approved.releasable()).isTrue();
        assertThat(approved.status()).isEqualTo(QueryStatus.APPROVED);
        assertThat(approved.requiredApprovals()).isEqualTo(1);
        assertThat(approved.grantedApprovals()).isEqualTo(1);
        assertThat(approved.decisions()).hasSize(1);
        assertThat(approved.frozen()).isFalse();

        // The pipeline confirms it proceeded.
        var executed = gateService.confirmExecution(requestId, fixture.orgId(), fixture.userId(),
                Set.of(), false, "10.0.0.1");
        assertThat(executed.status()).isEqualTo(QueryStatus.EXECUTED);
        assertThat(gateService.gateByRequestId(requestId, fixture.orgId(), fixture.userId(),
                Set.of()).releasable()).isFalse();

        // #741: the confirm maintained the per-environment version projection in the same tx.
        var versionRow = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(versionRow.getCurrentVersion()).isEqualTo("2.4.1");
        assertThat(versionRow.getCurrentRequestId()).isEqualTo(requestId);
        assertThat(versionRow.getDeployedAt()).isNotNull();
        assertThat(versionRow.getPreviousVersion()).isNull();
        assertThat(versionRow.getLastOutcome()).isNull();

        // First outcome report lands and publishes; an identical repeat is a 200-style no-op.
        var reported = outcomeService.reportOutcome(requestId, DeploymentOutcome.SUCCEEDED,
                "green", fixture.orgId(), fixture.userId(), Set.of(), "10.0.0.1");
        assertThat(reported.outcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
        assertThat(probe.outcomeEvents).hasSize(1);
        assertThat(probe.outcomeEvents.getFirst().outcome())
                .isEqualTo(DeploymentOutcome.SUCCEEDED);

        var repeat = outcomeService.reportOutcome(requestId, DeploymentOutcome.SUCCEEDED, "again",
                fixture.orgId(), fixture.userId(), Set.of(), null);
        assertThat(repeat.outcomeDetail()).isEqualTo("green");
        assertThat(probe.outcomeEvents).hasSize(1);

        // #741: the SUCCEEDED report stamped the projection without touching current/previous.
        var afterSuccess = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(afterSuccess.getLastOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
        assertThat(afterSuccess.getCurrentVersion()).isEqualTo("2.4.1");

        // A conflicting outcome is refused.
        assertThatThrownBy(() -> outcomeService.reportOutcome(requestId, DeploymentOutcome.FAILED,
                null, fixture.orgId(), fixture.userId(), Set.of(), null))
                .isInstanceOf(DeploymentOutcomeConflictException.class);
        assertThat(requestRepository.findById(requestId).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.EXECUTED);
    }

    @Test
    void deferredApprovedRequestIsAnnouncedOnceItsMomentPasses() {
        var fixture = fixture();
        var request = saveRequest(fixture, QueryStatus.APPROVED);
        request.setScheduledFor(Instant.now().plusSeconds(3600));
        // Rebind after every save — the returned copy carries the bumped @Version.
        request = requestRepository.save(request);

        // Still deferred: the scan skips it and the gate holds it.
        assertThat(requestRepository.findReleasableCandidateIds(Instant.now())).isEmpty();
        assertThat(gateService.gateByRequestId(request.getId(), fixture.orgId(), fixture.userId(),
                Set.of()).releasable()).isFalse();

        request.setScheduledFor(Instant.now().minusSeconds(1));
        request = requestRepository.save(request);

        assertThat(requestRepository.findReleasableCandidateIds(Instant.now()))
                .containsExactly(request.getId());
        assertThat(defaultGateService.markReleasable(request.getId())).isTrue();
        assertThat(probe.releasableEvents).hasSize(1);
        assertThat(probe.releasableEvents.getFirst().deploymentRequestId())
                .isEqualTo(request.getId());

        // One-shot: the stamped row leaves the scan and a second call announces nothing.
        assertThat(requestRepository.findReleasableCandidateIds(Instant.now())).isEmpty();
        assertThat(defaultGateService.markReleasable(request.getId())).isFalse();
        assertThat(probe.releasableEvents).hasSize(1);
    }

    @Test
    void rolledBackOutcomeOpensAFollowUpReviewTheSubmitterCannotAcknowledge() {
        var fixture = fixture();
        var request = saveRequest(fixture, QueryStatus.EXECUTED);

        outcomeService.reportOutcome(request.getId(), DeploymentOutcome.ROLLED_BACK, "regression",
                fixture.orgId(), fixture.userId(), Set.of(), null);

        var review = rollbackReviewRepository.findByDeploymentRequestId(request.getId())
                .orElseThrow();
        assertThat(review.getStatus()).isEqualTo(DeploymentRollbackReviewStatus.PENDING_REVIEW);
        assertThat(review.getSubmittedBy()).isEqualTo(fixture.userId());
        assertThat(review.getOutcomeDetail()).isEqualTo("regression");

        assertThatThrownBy(() -> rollbackReviewService.acknowledge(review.getId(), fixture.orgId(),
                fixture.userId(), "self"))
                .isInstanceOf(DeploymentRollbackReviewSelfAcknowledgeException.class);

        var reviewer = saveUser(organizationRepository.findById(fixture.orgId()).orElseThrow());
        var acknowledged = rollbackReviewService.acknowledge(review.getId(), fixture.orgId(),
                reviewer.getId(), "understood");
        assertThat(acknowledged.status()).isEqualTo(DeploymentRollbackReviewStatus.REVIEWED);
        assertThat(acknowledged.reviewedBy()).isEqualTo(reviewer.getId());

        var listed = rollbackReviewService.list(fixture.orgId(), null,
                new com.bablsoft.accessflow.core.api.PageRequest(0, 20, List.of()));
        assertThat(listed.content()).hasSize(1);

        // FAILED flip on a separate executed request.
        var failed = saveRequest(fixture, QueryStatus.EXECUTED);
        outcomeService.reportOutcome(failed.getId(), DeploymentOutcome.FAILED, "crashed",
                fixture.orgId(), fixture.userId(), Set.of(), null);
        assertThat(requestRepository.findById(failed.getId()).orElseThrow().getStatus())
                .isEqualTo(QueryStatus.FAILED);
    }

    @Test
    void promotingAndRollingBackMaintainsTheEnvironmentVersionProjection() {
        var fixture = fixture();

        // v1 deploys, then v2 promotes on top of it.
        var v1 = saveRequest(fixture, QueryStatus.APPROVED, "1.0.0");
        gateService.confirmExecution(v1.getId(), fixture.orgId(), fixture.userId(), Set.of(), false, null);
        var v2 = saveRequest(fixture, QueryStatus.APPROVED, "2.0.0");
        gateService.confirmExecution(v2.getId(), fixture.orgId(), fixture.userId(), Set.of(), false, null);

        var promoted = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(promoted.getCurrentVersion()).isEqualTo("2.0.0");
        assertThat(promoted.getCurrentRequestId()).isEqualTo(v2.getId());
        assertThat(promoted.getPreviousVersion()).isEqualTo("1.0.0");
        assertThat(promoted.getPreviousRequestId()).isEqualTo(v1.getId());

        // Rolling v2 back reverts the projection to v1 with the single-level undo spent.
        outcomeService.reportOutcome(v2.getId(), DeploymentOutcome.ROLLED_BACK, "regression",
                fixture.orgId(), fixture.userId(), Set.of(), null);
        var reverted = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(reverted.getCurrentVersion()).isEqualTo("1.0.0");
        assertThat(reverted.getCurrentRequestId()).isEqualTo(v1.getId());
        assertThat(reverted.getPreviousVersion()).isNull();
        assertThat(reverted.getPreviousRequestId()).isNull();
        assertThat(reverted.getLastOutcome()).isEqualTo(DeploymentOutcome.ROLLED_BACK);

        // v1 is current again, so its SUCCEEDED report stamps the projection.
        outcomeService.reportOutcome(v1.getId(), DeploymentOutcome.SUCCEEDED, null,
                fixture.orgId(), fixture.userId(), Set.of(), null);
        assertThat(environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow().getLastOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
    }

    @Test
    void aBreachedVerificationFailsTheRequestWithoutRevertingAndAcceptsALaterRollback() {
        var fixture = fixture();
        // Written straight to the column: the write-time validator refuses an unresolvable host,
        // which is exactly what the sample-time policy must turn into a failed sample.
        jdbcTemplate.update("UPDATE deployment_environments SET verification = ?::jsonb WHERE id = ?",
                """
                {"window":"PT10M","sampleInterval":"PT1S","failureThreshold":1,"checks":[
                  {"kind":"HTTP_HEALTH","name":"health",
                   "url":"https://nonexistent.invalid/health","expectedStatus":200}]}
                """, fixture.environmentId());
        var request = saveRequest(fixture, QueryStatus.APPROVED);
        gateService.confirmExecution(request.getId(), fixture.orgId(), fixture.userId(), Set.of(),
                false, null);
        var reported = outcomeService.reportOutcome(request.getId(), DeploymentOutcome.SUCCEEDED,
                "green", fixture.orgId(), fixture.userId(), Set.of(), null);
        assertThat(reported.verificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        assertThat(reported.verificationStartedAt()).isNotNull();
        assertThat(requestRepository.findVerificationDueIds()).contains(request.getId());

        // One job tick (scheduling is disabled in tests, so nothing else holds its ShedLock).
        verificationJob.run();

        var breached = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(breached.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(breached.getOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
        assertThat(breached.getVerificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(breached.getVerificationDetail()).isEqualTo("health: 1/1 failed samples");
        assertThat(breached.getVerificationFinishedAt()).isNotNull();
        assertThat(requestRepository.findVerificationDueIds()).doesNotContain(request.getId());
        assertThat(probe.verificationFailedEvents).singleElement()
                .satisfies(e -> assertThat(e.deploymentRequestId()).isEqualTo(request.getId()));
        // No rollback happened: the projection still shows the new version as current.
        var versionRow = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(versionRow.getCurrentVersion()).isEqualTo("2.4.1");
        assertThat(versionRow.getLastOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);

        var samples = requestService.listVerificationSamples(request.getId(), fixture.orgId(),
                fixture.userId(), Set.of());
        assertThat(samples).singleElement().satisfies(sample -> {
            assertThat(sample.checkName()).isEqualTo("health");
            assertThat(sample.passed()).isFalse();
        });
        var gate = gateService.gateByRequestId(request.getId(), fixture.orgId(), fixture.userId(),
                Set.of());
        assertThat(gate.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(gate.releasable()).isFalse();

        // The carve-out: the pipeline now reports the rollback it performed.
        var rolledBack = outcomeService.reportOutcome(request.getId(),
                DeploymentOutcome.ROLLED_BACK, "rolled back", fixture.orgId(), fixture.userId(),
                Set.of(), null);
        assertThat(rolledBack.outcome()).isEqualTo(DeploymentOutcome.ROLLED_BACK);
        assertThat(rolledBack.status()).isEqualTo(QueryStatus.FAILED);
        var reverted = environmentVersionRepository.findByEnvironmentId(fixture.environmentId())
                .orElseThrow();
        assertThat(reverted.getCurrentVersion()).isNull();
        assertThat(reverted.getLastOutcome()).isEqualTo(DeploymentOutcome.ROLLED_BACK);
        assertThat(rollbackReviewRepository.findByDeploymentRequestId(request.getId())).isPresent();
        // A replay of the rollback is idempotent.
        assertThat(outcomeService.reportOutcome(request.getId(), DeploymentOutcome.ROLLED_BACK,
                null, fixture.orgId(), fixture.userId(), Set.of(), null).outcomeDetail())
                .isEqualTo("rolled back");
    }

    @Test
    void pushedSamplesCountApartFromScheduledChecksAndBreachAtThePipelineThreshold() {
        var fixture = fixture();
        // A scheduled check that can never be reached: a threshold of 20 over a long window.
        jdbcTemplate.update("UPDATE deployment_environments SET verification = ?::jsonb WHERE id = ?",
                """
                {"window":"PT10M","sampleInterval":"PT5M","failureThreshold":20,
                 "pipelineFailureThreshold":2,"checks":[
                  {"kind":"HTTP_HEALTH","name":"health",
                   "url":"https://nonexistent.invalid/health","expectedStatus":200}]}
                """, fixture.environmentId());
        var request = saveRequest(fixture, QueryStatus.APPROVED);
        gateService.confirmExecution(request.getId(), fixture.orgId(), fixture.userId(), Set.of(),
                false, null);

        // Before the SUCCEEDED report the window has not opened.
        assertThatThrownBy(() -> sampleService.submit(pushed(fixture, request, "early", true)))
                .isInstanceOf(DeploymentVerificationNotRunningException.class);

        outcomeService.reportOutcome(request.getId(), DeploymentOutcome.SUCCEEDED, "green",
                fixture.orgId(), fixture.userId(), Set.of(), null);

        var passed = sampleService.submit(pushed(fixture, request, "canary-1", true));
        assertThat(passed.created()).isTrue();
        assertThat(passed.verificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        // A pushed failure named after the scheduled check never counts against that check.
        var firstFailure = sampleService.submit(new SubmitVerificationSampleCommand(
                request.getId(), fixture.orgId(), fixture.userId(), Set.of(), "canary-2", "health",
                false, "step 2 of 4", "5xx spike", null));
        assertThat(firstFailure.verificationStatus()).isEqualTo(VerificationStatus.RUNNING);
        // A retried step writes nothing and does not count twice.
        var replay = sampleService.submit(new SubmitVerificationSampleCommand(request.getId(),
                fixture.orgId(), fixture.userId(), Set.of(), "canary-2", "health", false,
                "step 2 of 4", "5xx spike", null));
        assertThat(replay.created()).isFalse();
        assertThat(replay.sample().id()).isEqualTo(firstFailure.sample().id());
        assertThatThrownBy(() -> sampleService.submit(pushed(fixture, request, "canary-2", true)))
                .isInstanceOf(DeploymentVerificationSampleConflictException.class);
        assertThat(requestRepository.findById(request.getId()).orElseThrow()
                .getVerificationStatus()).isEqualTo(VerificationStatus.RUNNING);

        var breaching = sampleService.submit(pushed(fixture, request, "canary-3", false));

        assertThat(breaching.created()).isTrue();
        assertThat(breaching.verificationStatus()).isEqualTo(VerificationStatus.FAILED);
        var breached = requestRepository.findById(request.getId()).orElseThrow();
        assertThat(breached.getStatus()).isEqualTo(QueryStatus.FAILED);
        assertThat(breached.getOutcome()).isEqualTo(DeploymentOutcome.SUCCEEDED);
        assertThat(breached.getVerificationStatus()).isEqualTo(VerificationStatus.FAILED);
        assertThat(breached.getVerificationDetail()).isEqualTo("pipeline: 2/2 failed samples");
        assertThat(probe.verificationFailedEvents).singleElement()
                .satisfies(e -> assertThat(e.deploymentRequestId()).isEqualTo(request.getId()));

        // The retry of the breaching sample is still answered; a new step is refused.
        assertThat(sampleService.submit(pushed(fixture, request, "canary-3", false)).created())
                .isFalse();
        assertThatThrownBy(() -> sampleService.submit(pushed(fixture, request, "canary-4", true)))
                .isInstanceOf(DeploymentVerificationNotRunningException.class);

        var samples = requestService.listVerificationSamples(request.getId(), fixture.orgId(),
                fixture.userId(), Set.of());
        assertThat(samples).extracting(DeploymentVerificationSampleView::stepKey)
                .containsExactly("canary-1", "canary-2", "canary-3");
        assertThat(samples).extracting(DeploymentVerificationSampleView::source)
                .containsOnly(VerificationSampleSource.PIPELINE);
        // The carve-out still applies after a pushed breach.
        assertThat(outcomeService.reportOutcome(request.getId(), DeploymentOutcome.ROLLED_BACK,
                "rolled back", fixture.orgId(), fixture.userId(), Set.of(), null).outcome())
                .isEqualTo(DeploymentOutcome.ROLLED_BACK);
    }

    @Test
    void concurrentPushesAreSerializedOnTheRequestRow() throws Exception {
        var fixture = fixture();
        jdbcTemplate.update("UPDATE deployment_environments SET verification = ?::jsonb WHERE id = ?",
                """
                {"window":"PT10M","sampleInterval":"PT5M","failureThreshold":20,
                 "pipelineFailureThreshold":2,"checks":[
                  {"kind":"HTTP_HEALTH","name":"health",
                   "url":"https://nonexistent.invalid/health","expectedStatus":200}]}
                """, fixture.environmentId());
        var request = saveRequest(fixture, QueryStatus.APPROVED);
        gateService.confirmExecution(request.getId(), fixture.orgId(), fixture.userId(), Set.of(),
                false, null);
        outcomeService.reportOutcome(request.getId(), DeploymentOutcome.SUCCEEDED, "green",
                fixture.orgId(), fixture.userId(), Set.of(), null);

        // The same step retried in parallel: one row, one 201, the rest idempotent replays —
        // never a unique-index failure.
        List<SubmitResult> sameStep = inParallel(4,
                i -> sampleService.submit(pushed(fixture, request, "canary-1", false)));
        assertThat(sameStep).filteredOn(SubmitResult::created).hasSize(1);
        assertThat(sameStep).extracting(result -> result.sample().id()).containsOnly(
                sameStep.getFirst().sample().id());
        assertThat(requestService.listVerificationSamples(request.getId(), fixture.orgId(),
                fixture.userId(), Set.of())).hasSize(1);

        // Two different failing steps racing at threshold - 1: exactly one of them breaches, and
        // the other finds the window closed or lands before it — never two breaches.
        var failures = new java.util.concurrent.atomic.AtomicInteger();
        List<SubmitResult> racing = inParallel(2, i -> {
            try {
                return sampleService.submit(pushed(fixture, request, "canary-race-" + i, false));
            } catch (DeploymentVerificationNotRunningException ex) {
                failures.incrementAndGet();
                return null;
            }
        });
        assertThat(racing.stream().filter(java.util.Objects::nonNull)
                .filter(result -> result.verificationStatus() == VerificationStatus.FAILED))
                .hasSize(1);
        assertThat(failures.get() + racing.stream().filter(java.util.Objects::nonNull).count())
                .isEqualTo(2);
        assertThat(requestRepository.findById(request.getId()).orElseThrow()
                .getVerificationDetail()).isEqualTo("pipeline: 2/2 failed samples");
        assertThat(probe.verificationFailedEvents).hasSize(1);
    }

    /** Runs {@code task} on {@code threads} threads released together. */
    private static <R> List<R> inParallel(int threads, java.util.function.IntFunction<R> task)
            throws Exception {
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<R>>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return task.apply(index);
                }));
            }
            start.countDown();
            var results = new java.util.ArrayList<R>();
            for (var future : futures) {
                results.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private static SubmitVerificationSampleCommand pushed(Fixture fixture,
                                                          DeploymentRequestEntity request,
                                                          String stepKey, boolean passed) {
        return new SubmitVerificationSampleCommand(request.getId(), fixture.orgId(),
                fixture.userId(), Set.of(), stepKey, null, passed, null, null, null);
    }

    @Test
    void aSucceededReportWithoutVerificationConfigIsSkipped() {
        var fixture = fixture();
        var request = saveRequest(fixture, QueryStatus.EXECUTED);

        var reported = outcomeService.reportOutcome(request.getId(), DeploymentOutcome.SUCCEEDED,
                null, fixture.orgId(), fixture.userId(), Set.of(), null);

        assertThat(reported.verificationStatus()).isEqualTo(VerificationStatus.SKIPPED);
        assertThat(reported.verificationDetail()).isEqualTo("no verification configured");
        assertThat(requestRepository.findVerificationDueIds()).doesNotContain(request.getId());
    }

    /** Submits through the service and waits for the async routing to land in PENDING_REVIEW. */
    private UUID submitToPendingReview(Fixture fixture) {
        var result = requestService.submit(new SubmitDeploymentRequestCommand(fixture.pipelineId(),
                "production", fixture.orgId(), fixture.userId(), false, "2.4.1", "abc123",
                "ghcr.io/app:2.4.1", "https://ci/run/1", "run-" + UUID.randomUUID(),
                Map.of("changelog", "ship"), "ship it", null, null, "10.0.0.1"));
        var requestId = result.request().id();
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(requestRepository.findById(requestId).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        return requestId;
    }

    private DeploymentRequestEntity saveRequest(Fixture fixture, QueryStatus status) {
        return saveRequest(fixture, status, "2.4.1");
    }

    private DeploymentRequestEntity saveRequest(Fixture fixture, QueryStatus status,
                                                String version) {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setPipelineId(fixture.pipelineId());
        entity.setEnvironmentId(fixture.environmentId());
        entity.setOrganizationId(fixture.orgId());
        entity.setSubmittedBy(fixture.userId());
        entity.setVersion(version);
        entity.setStatus(status);
        entity.setRequiredApprovals(1);
        return requestRepository.save(entity);
    }

    private record Fixture(UUID orgId, UUID userId, UUID pipelineId, UUID environmentId,
                           String pipelineName) {
    }

    private Fixture fixture() {
        var org = saveOrg();
        var user = saveUser(org);
        // AI analysis off, so the analysis listener skips and routing lands in PENDING_REVIEW; the
        // environment requires a single approval and resolves no review plan.
        var pipelineName = "payments-" + UUID.randomUUID();
        var pipeline = pipelineService.create(new CreateDeploymentPipelineCommand(org.getId(),
                pipelineName, PipelineProvider.GITHUB_ACTIONS, null, null, null, false, null));
        var environment = pipelineService.createEnvironment(pipeline.id(), org.getId(),
                new CreateDeploymentEnvironmentCommand("production", 1, true, 1, null, false, null, null, null, null));
        permissionService.grantPermission(pipeline.id(), org.getId(), user.getId(),
                new GrantDeploymentPermissionCommand(user.getId(), true, false, null));
        return new Fixture(org.getId(), user.getId(), pipeline.id(), environment.id(),
                pipelineName);
    }

    private OrganizationEntity saveOrg() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Org-" + UUID.randomUUID());
        org.setSlug("org-" + UUID.randomUUID());
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(UUID.randomUUID() + "@example.com");
        user.setDisplayName("User");
        user.setPasswordHash("x");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }
}
