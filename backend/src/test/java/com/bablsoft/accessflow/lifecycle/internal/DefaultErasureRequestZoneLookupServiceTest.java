package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultErasureRequestZoneLookupServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID REQ = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();

    @Mock
    private DeletionRequestRepository repository;

    private DefaultErasureRequestZoneLookupService service;

    @BeforeEach
    void setUp() {
        service = new DefaultErasureRequestZoneLookupService(repository);
    }

    @Test
    void returnsTheDatasourceTheRequestNames() {
        var request = new DeletionRequestEntity();
        request.setDatasourceId(DS);
        when(repository.findByIdAndOrganizationId(REQ, ORG)).thenReturn(Optional.of(request));

        assertThat(service.findDatasourceId(REQ, ORG)).contains(DS);
    }

    /** The organization is part of the question, so the only read is the one that carries it. */
    @Test
    void isEmptyWhenTheOrganizationHasNoSuchRequest() {
        when(repository.findByIdAndOrganizationId(REQ, ORG)).thenReturn(Optional.empty());

        assertThat(service.findDatasourceId(REQ, ORG)).isEmpty();
        verify(repository).findByIdAndOrganizationId(REQ, ORG);
        verifyNoMoreInteractions(repository);
    }
}
