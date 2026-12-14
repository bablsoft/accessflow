package com.bablsoft.accessflow.deploygov.internal;

import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.entity.DeploymentRequestQueryEntity;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestQueryRepository;
import com.bablsoft.accessflow.deploygov.internal.persistence.repo.DeploymentRequestRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DeploymentRequestInserterTest {

    private final DeploymentRequestRepository repository = mock(DeploymentRequestRepository.class);
    private final DeploymentRequestQueryRepository linkedQueryRepository =
            mock(DeploymentRequestQueryRepository.class);
    private final DeploymentRequestInserter inserter =
            new DeploymentRequestInserter(repository, linkedQueryRepository);

    @Test
    void insertFlushesSoAConstraintViolationSurfacesImmediately() {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());

        inserter.insert(entity, List.of());

        verify(repository).saveAndFlush(entity);
        verify(linkedQueryRepository, never()).saveAllAndFlush(any());
    }

    /** #1031: the links commit with the row, so a replay never sees the row without them. */
    @Test
    void theLinkedQueriesAreWrittenAfterTheRowInTheSameBoundary() {
        var entity = new DeploymentRequestEntity();
        entity.setId(UUID.randomUUID());
        var link = new DeploymentRequestQueryEntity();
        link.setDeploymentRequestId(entity.getId());

        inserter.insert(entity, List.of(link));

        var order = inOrder(repository, linkedQueryRepository);
        order.verify(repository).saveAndFlush(entity);
        order.verify(linkedQueryRepository).saveAllAndFlush(List.of(link));
    }

    @Test
    void theViolationPropagatesRatherThanBeingSwallowed() {
        var entity = new DeploymentRequestEntity();
        doThrow(new DataIntegrityViolationException("uq_deployment_requests_trigger_idem"))
                .when(repository).saveAndFlush(entity);

        assertThatThrownBy(() -> inserter.insert(entity, List.of(new DeploymentRequestQueryEntity())))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(linkedQueryRepository, never()).saveAllAndFlush(any());
    }

    /**
     * The whole point of this class. Swallowing the exception inside the boundary, or running on the
     * caller's transaction, would leave the submit path unable to re-read the winning row after a
     * trigger-idempotency race.
     */
    @Test
    void insertRunsOnItsOwnTransaction() throws Exception {
        var annotation = DeploymentRequestInserter.class
                .getDeclaredMethod("insert", DeploymentRequestEntity.class, List.class)
                .getAnnotation(Transactional.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }
}
