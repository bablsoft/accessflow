package com.bablsoft.accessflow.deploygov.internal.persistence.repo;

import com.bablsoft.accessflow.deploygov.api.VerificationSampleSource;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentVerificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeploymentVerificationRepository
        extends JpaRepository<DeploymentVerificationEntity, UUID> {

    List<DeploymentVerificationEntity> findByDeploymentRequestIdOrderBySampledAtAsc(
            UUID deploymentRequestId);

    /** Failed samples of one scheduled check; {@code source} keeps pushed samples out (#1331). */
    long countByDeploymentRequestIdAndSourceAndCheckNameAndPassedFalse(
            UUID deploymentRequestId, VerificationSampleSource source, String checkName);

    /** Every failed sample of one source — the {@code pipeline} pseudo-check's count (#1331). */
    long countByDeploymentRequestIdAndSourceAndPassedFalse(UUID deploymentRequestId,
                                                           VerificationSampleSource source);

    long countByDeploymentRequestIdAndSource(UUID deploymentRequestId,
                                             VerificationSampleSource source);

    Optional<DeploymentVerificationEntity> findByDeploymentRequestIdAndStepKey(
            UUID deploymentRequestId, String stepKey);
}
