package com.bablsoft.accessflow.lifecycle.internal.persistence.repo;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.lifecycle.api.ErasureStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleSubjectType;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the repository's JPQL against a real Postgres — guards against Hibernate rendering the
 * {@code status} predicate with a cast to the Java enum class name instead of the
 * {@code erasure_status} Postgres enum type (#546).
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class DeletionRequestRepositoryIntegrationTest {

    @Autowired DeletionRequestRepository repository;

    private static final Instant CUTOFF = Instant.parse("2026-06-22T00:00:00Z");

    @BeforeEach
    @AfterEach
    void cleanup() {
        repository.deleteAll();
    }

    @Test
    void findTimedOutPendingReviewIds_returnsPendingReviewRowsPastCutoff() {
        var timedOut = repository.save(
                newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF.minusSeconds(60)));

        var ids = repository.findTimedOutPendingReviewIds(ErasureStatus.PENDING_REVIEW, CUTOFF);

        assertThat(ids).containsExactly(timedOut.getId());
    }

    @Test
    void findTimedOutPendingReviewIds_excludesRowsUpdatedAfterCutoff() {
        repository.save(newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF.plusSeconds(60)));

        var ids = repository.findTimedOutPendingReviewIds(ErasureStatus.PENDING_REVIEW, CUTOFF);

        assertThat(ids).isEmpty();
    }

    @Test
    void findTimedOutPendingReviewIds_excludesOtherStatuses() {
        repository.save(newRequest(ErasureStatus.APPROVED, CUTOFF.minusSeconds(60)));
        repository.save(newRequest(ErasureStatus.PENDING_SCOPE_AI, CUTOFF.minusSeconds(60)));

        var ids = repository.findTimedOutPendingReviewIds(ErasureStatus.PENDING_REVIEW, CUTOFF);

        assertThat(ids).isEmpty();
    }

    @Test
    void findIdsByStatus_filtersByStatus() {
        var approved = repository.save(newRequest(ErasureStatus.APPROVED, CUTOFF));
        repository.save(newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF));

        var ids = repository.findIdsByStatus(ErasureStatus.APPROVED);

        assertThat(ids).containsExactly(approved.getId());
    }

    @Test
    void pendingRequestsCanBeKeptToSomeDatasources() {
        var kept = newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF);
        var organizationId = kept.getOrganizationId();
        repository.save(kept);
        var otherDatasource = newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF.plusSeconds(1));
        otherDatasource.setOrganizationId(organizationId);
        repository.save(otherDatasource);
        var otherStatus = newRequest(ErasureStatus.APPROVED, CUTOFF);
        otherStatus.setOrganizationId(organizationId);
        otherStatus.setDatasourceId(kept.getDatasourceId());
        repository.save(otherStatus);

        var found = repository.findAllByOrganizationIdAndStatusAndDatasourceIdInOrderByCreatedAtAsc(
                organizationId, ErasureStatus.PENDING_REVIEW, List.of(kept.getDatasourceId()));

        assertThat(found).extracting(DeletionRequestEntity::getId).containsExactly(kept.getId());
    }

    /** The read by id and the network-zone lookup both find a request through this query. */
    @Test
    void findByIdAndOrganizationId_staysInsideTheOrganization() {
        var request = repository.save(newRequest(ErasureStatus.PENDING_REVIEW, CUTOFF));

        assertThat(repository.findByIdAndOrganizationId(request.getId(), request.getOrganizationId()))
                .isPresent();
        assertThat(repository.findByIdAndOrganizationId(request.getId(), UUID.randomUUID())).isEmpty();
    }

    private DeletionRequestEntity newRequest(ErasureStatus status, Instant updatedAt) {
        var entity = new DeletionRequestEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(UUID.randomUUID());
        entity.setDatasourceId(UUID.randomUUID());
        entity.setSubjectType(LifecycleSubjectType.EMAIL);
        entity.setSubjectIdentifier("subject@example.com");
        entity.setTargetColumns(new String[0]);
        entity.setStatus(status);
        entity.setRequestedBy(UUID.randomUUID());
        entity.setCreatedAt(updatedAt);
        entity.setUpdatedAt(updatedAt);
        return entity;
    }
}
