package com.bablsoft.accessflow.workflow.internal.persistence.repo;

import com.bablsoft.accessflow.workflow.internal.persistence.entity.QueryDecisionExplanationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface QueryDecisionExplanationRepository
        extends JpaRepository<QueryDecisionExplanationEntity, UUID> {

    boolean existsByQueryRequestId(UUID queryRequestId);

    Optional<QueryDecisionExplanationEntity> findByQueryRequestId(UUID queryRequestId);
}
