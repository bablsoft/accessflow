package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.deploygov.api.DeploymentRequestNotFoundException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationNotRunningException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleConflictException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleLimitException;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleService;
import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationSampleView;
import com.bablsoft.accessflow.deploygov.api.SubmitVerificationSampleCommand;
import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.api.VerificationStatus;
import com.bablsoft.accessflow.deploygov.internal.DeploymentRequestActorGuard;
import com.bablsoft.accessflow.deploygov.internal.DeploymentRequestStateService;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentVerificationEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentVerificationRepository;
import com.bablsoft.accessflow.deploygov.internal.verification.DeploymentVerificationConfigCodec.VerificationConfigParseException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Pipeline-pushed verification samples (#1331). The request row is locked first, so pushes for one
 * request are serialized against each other and against the sampling job: the step-key lookup, the
 * insert, the failed-sample count and any breach all see one consistent state, and the unique
 * index on {@code (deployment_request_id, step_key)} is only a backstop.
 *
 * <p>A replayed step key is answered before the window check on purpose: the retry of the very
 * sample that breached finds the window closed, and must still succeed.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DefaultDeploymentVerificationSampleService
        implements DeploymentVerificationSampleService {

    static final String TRIGGER = "pipeline_sample";

    private final DeploymentRequestRepository requestRepository;
    private final DeploymentVerificationRepository verificationRepository;
    private final DeploymentRequestActorGuard actorGuard;
    private final DeploymentRequestStateService stateService;
    private final DeploymentVerificationConfigCodec codec;
    private final Clock clock;

    @Override
    @Transactional
    public SubmitResult submit(SubmitVerificationSampleCommand command) {
        var id = command.deploymentRequestId();
        var request = requestRepository.findByIdForUpdate(id)
                .filter(row -> row.getOrganizationId().equals(command.organizationId()))
                .orElseThrow(() -> new DeploymentRequestNotFoundException(id));
        actorGuard.requireActor(request, command.callerId(), command.callerPermissions());

        var existing = verificationRepository.findByDeploymentRequestIdAndStepKey(id,
                command.stepKey());
        if (existing.isPresent()) {
            if (existing.get().isPassed() != command.passed()) {
                throw new DeploymentVerificationSampleConflictException(id, command.stepKey());
            }
            return new SubmitResult(toView(existing.get()), false,
                    request.getVerificationStatus());
        }
        if (request.getStatus() != QueryStatus.EXECUTED
                || request.getVerificationStatus() != VerificationStatus.RUNNING) {
            throw new DeploymentVerificationNotRunningException(id,
                    request.getVerificationStatus());
        }
        // Failures are bounded by the threshold; passes are not, so the window needs its own cap.
        if (verificationRepository.countByDeploymentRequestIdAndSource(id,
                VerificationSampleSource.PIPELINE) >= MAX_PUSHED_SAMPLES) {
            throw new DeploymentVerificationSampleLimitException(id, MAX_PUSHED_SAMPLES);
        }

        var sample = verificationRepository.saveAndFlush(toEntity(request, command));
        // A breach mutates this same managed row, so its status is the answer either way.
        boolean breached = breach(request, command);
        return new SubmitResult(toView(sample), true,
                breached ? VerificationStatus.FAILED : request.getVerificationStatus());
    }

    /** Fails the verification when the pushed failures have reached the pipeline threshold. */
    private boolean breach(DeploymentRequestEntity request, SubmitVerificationSampleCommand command) {
        var id = request.getId();
        var config = readConfig(request);
        if (config == null) {
            // Fail closed, like the job: a running verification whose snapshot cannot be read
            // must not pass.
            log.warn("Deployment request {} has an unreadable verification snapshot", id);
            return stateService.markVerificationFailed(id, null,
                    DefaultDeploymentVerificationService.UNREADABLE_CONFIG, TRIGGER,
                    command.callerId(), command.ipAddress());
        }
        if (command.passed()) {
            return false;
        }
        long failed = verificationRepository.countByDeploymentRequestIdAndSourceAndPassedFalse(id,
                VerificationSampleSource.PIPELINE);
        int threshold = config.effectivePipelineFailureThreshold();
        if (failed < threshold) {
            return false;
        }
        var detail = PIPELINE_CHECK + ": " + failed + "/" + threshold + " failed samples";
        return stateService.markVerificationFailed(id, PIPELINE_CHECK, detail, TRIGGER,
                command.callerId(), command.ipAddress());
    }

    private DeploymentVerificationConfig readConfig(DeploymentRequestEntity request) {
        try {
            return codec.fromJson(request.getVerificationConfig());
        } catch (VerificationConfigParseException ex) {
            return null;
        }
    }

    private DeploymentVerificationEntity toEntity(DeploymentRequestEntity request,
                                                  SubmitVerificationSampleCommand command) {
        var entity = new DeploymentVerificationEntity();
        entity.setId(UUID.randomUUID());
        entity.setDeploymentRequestId(request.getId());
        entity.setOrganizationId(request.getOrganizationId());
        entity.setCheckName(command.checkName() == null || command.checkName().isBlank()
                ? PIPELINE_CHECK : command.checkName().strip());
        entity.setSource(VerificationSampleSource.PIPELINE);
        entity.setStepKey(command.stepKey());
        entity.setSampledAt(clock.instant());
        entity.setPassed(command.passed());
        entity.setObservedValue(command.observedValue());
        entity.setDetail(command.detail());
        return entity;
    }

    public static DeploymentVerificationSampleView toView(DeploymentVerificationEntity sample) {
        return new DeploymentVerificationSampleView(sample.getId(),
                sample.getDeploymentRequestId(), sample.getCheckName(), sample.getCheckKind(),
                sample.getSampledAt(), sample.isPassed(), sample.getObservedValue(),
                sample.getDetail(), sample.getSource(), sample.getStepKey());
    }
}
