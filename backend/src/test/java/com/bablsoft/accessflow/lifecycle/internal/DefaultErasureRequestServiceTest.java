package com.bablsoft.accessflow.lifecycle.internal;

import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.lifecycle.api.DeletionRequestInvalidStateException;
import com.bablsoft.accessflow.lifecycle.api.DeletionRequestNotFoundException;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestService.SubmitErasureCommand;
import com.bablsoft.accessflow.lifecycle.api.ErasureRequestView;
import com.bablsoft.accessflow.lifecycle.api.ErasureStatus;
import com.bablsoft.accessflow.lifecycle.api.LifecycleSubjectType;
import com.bablsoft.accessflow.lifecycle.events.ErasureRequestSubmittedEvent;
import com.bablsoft.accessflow.lifecycle.internal.persistence.entity.DeletionRequestEntity;
import com.bablsoft.accessflow.lifecycle.internal.persistence.repo.DeletionRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultErasureRequestServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DS = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID REQ = UUID.randomUUID();

    @Mock
    private DeletionRequestRepository repository;
    @Mock
    private ErasureRequestViewMapper mapper;
    @Mock
    private ErasureConditionValidator conditionValidator;
    @Mock
    private ErasureConditionCodec conditionCodec;
    @Mock
    private LifecycleDatasourceGuard datasourceGuard;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private DefaultErasureRequestService service;

    @BeforeEach
    void setUp() {
        var clock = Clock.fixed(Instant.parse("2026-06-29T00:00:00Z"), ZoneOffset.UTC);
        service = new DefaultErasureRequestService(repository, mapper, conditionValidator,
                conditionCodec, datasourceGuard, eventPublisher, clock);
    }

    @Test
    void submit_persistsAndPublishesEvent() {
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(mapper.toView(any())).thenReturn(stubView(ErasureStatus.PENDING_SCOPE_AI));

        service.submit(new SubmitErasureCommand(ORG, DS, LifecycleSubjectType.EMAIL,
                "user@example.com", null, null, null, null, "GDPR", USER));

        verify(repository).save(any(DeletionRequestEntity.class));
        verify(eventPublisher).publishEvent(any(ErasureRequestSubmittedEvent.class));
    }

    @Test
    void submit_refusesADatasourceOfAnotherOrganization() {
        doThrow(new DatasourceNotFoundException(DS)).when(datasourceGuard)
                .requireInOrganization(DS, ORG);

        assertThatThrownBy(() -> service.submit(new SubmitErasureCommand(ORG, DS,
                LifecycleSubjectType.EMAIL, "user@example.com", null, null, null, null, "GDPR",
                USER))).isInstanceOf(DatasourceNotFoundException.class);

        verify(repository, never()).save(any());
        verifyNoInteractions(eventPublisher, conditionValidator);
    }

    @Test
    void listMine_defaultsToNewestFirstThenId() {
        assertThat(sortUsedByListMine(PageRequest.of(0, 20))).isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
    }

    @Test
    void listMine_keepsARequestedSort() {
        assertThat(sortUsedByListMine(PageRequest.of(0, 20, SortOrder.asc("status"))))
                .isEqualTo(Sort.by("status"));
    }

    private Sort sortUsedByListMine(PageRequest pageRequest) {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(repository.findAllByOrganizationIdAndRequestedBy(eq(ORG), eq(USER),
                pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));
        service.listMine(ORG, USER, pageRequest);
        return pageable.getValue().getSort();
    }

    @Test
    void submit_rejectsEmptyRequest() {
        assertThatThrownBy(() -> service.submit(new SubmitErasureCommand(ORG, DS, null, null,
                null, null, null, null, "GDPR", USER)))
                .isInstanceOf(com.bablsoft.accessflow.lifecycle.api.InvalidErasureConfigException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void get_returnsTheRequestersOwnRequest() {
        var entity = entity(ErasureStatus.PENDING_REVIEW);
        var view = stubView(ErasureStatus.PENDING_REVIEW);
        when(repository.findByIdAndOrganizationId(REQ, ORG)).thenReturn(Optional.of(entity));
        when(mapper.toView(entity)).thenReturn(view);

        assertThat(service.get(REQ, USER, ORG)).isSameAs(view);
    }

    /** Being in the requester's organization is not enough, whatever the caller may review. */
    @Test
    void get_throwsWhenSubmittedBySomeoneElse() {
        var entity = entity(ErasureStatus.PENDING_REVIEW);
        when(repository.findByIdAndOrganizationId(REQ, ORG)).thenReturn(Optional.of(entity));
        // Never reached. Without it, a request that got past the check would map to null and
        // still end in the not-found error, so this test could not fail.
        lenient().when(mapper.toView(entity)).thenReturn(stubView(ErasureStatus.PENDING_REVIEW));

        assertThatThrownBy(() -> service.get(REQ, UUID.randomUUID(), ORG))
                .isInstanceOf(DeletionRequestNotFoundException.class)
                .hasMessage(new DeletionRequestNotFoundException(REQ).getMessage());
        verify(mapper, never()).toView(any());
    }

    @Test
    void get_throwsWhenMissing() {
        when(repository.findByIdAndOrganizationId(REQ, ORG)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(REQ, USER, ORG))
                .isInstanceOf(DeletionRequestNotFoundException.class)
                .hasMessage(new DeletionRequestNotFoundException(REQ).getMessage());
    }

    @Test
    void cancel_transitionsToCancelledWhenPendingReview() {
        var entity = entity(ErasureStatus.PENDING_REVIEW);
        when(repository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        when(repository.save(entity)).thenReturn(entity);

        service.cancel(REQ, USER, ORG);

        assertThat(entity.getStatus()).isEqualTo(ErasureStatus.CANCELLED);
    }

    @Test
    void cancel_throwsWhenForeign() {
        var entity = entity(ErasureStatus.PENDING_REVIEW);
        entity.setRequestedBy(UUID.randomUUID());
        when(repository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        assertThatThrownBy(() -> service.cancel(REQ, USER, ORG))
                .isInstanceOf(DeletionRequestNotFoundException.class);
    }

    @Test
    void cancel_throwsWhenNotCancellable() {
        var entity = entity(ErasureStatus.APPROVED);
        when(repository.findByIdForUpdate(REQ)).thenReturn(Optional.of(entity));
        assertThatThrownBy(() -> service.cancel(REQ, USER, ORG))
                .isInstanceOf(DeletionRequestInvalidStateException.class);
        verify(repository, never()).save(any());
    }

    private DeletionRequestEntity entity(ErasureStatus status) {
        var e = new DeletionRequestEntity();
        e.setId(REQ);
        e.setOrganizationId(ORG);
        e.setDatasourceId(DS);
        e.setRequestedBy(USER);
        e.setSubjectType(LifecycleSubjectType.EMAIL);
        e.setSubjectIdentifier("user@example.com");
        e.setStatus(status);
        return e;
    }

    private static ErasureRequestView stubView(ErasureStatus status) {
        return new ErasureRequestView(REQ, ORG, DS, "DS", LifecycleSubjectType.EMAIL,
                "user@example.com", null, java.util.List.of(), null, null, status, "GDPR", USER,
                "u@e.com", null, null, null, null, null, null, Instant.now(), Instant.now());
    }
}
