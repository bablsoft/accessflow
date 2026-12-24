package com.bablsoft.accessflow.access.internal;

import com.bablsoft.accessflow.access.api.AccessGrantStatus;
import com.bablsoft.accessflow.access.api.AccessRequestNotCancellableException;
import com.bablsoft.accessflow.access.api.AccessRequestNotFoundException;
import com.bablsoft.accessflow.access.api.AccessRequestService.SubmitCommand;
import com.bablsoft.accessflow.access.api.AccessRequestView;
import com.bablsoft.accessflow.access.api.AccessResourceKind;
import com.bablsoft.accessflow.access.api.InvalidAccessDurationException;
import com.bablsoft.accessflow.access.api.InvalidAccessOperationsException;
import com.bablsoft.accessflow.access.events.AccessRequestSubmittedEvent;
import com.bablsoft.accessflow.access.internal.config.AccessProperties;
import com.bablsoft.accessflow.access.internal.persistence.entity.AccessGrantRequestEntity;
import com.bablsoft.accessflow.access.internal.persistence.repo.AccessGrantRequestRepository;
import com.bablsoft.accessflow.apigov.api.ApiConnectorLookupService;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiConnectorRef;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.core.api.DatabaseSchemaView;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.bablsoft.accessflow.core.api.DatasourceNotFoundException;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAccessRequestServiceTest {

    @Mock AccessGrantRequestRepository requestRepository;
    @Mock AccessGrantRequestStateService stateService;
    @Mock AccessRequestViewMapper viewMapper;
    @Mock DatasourceLookupService datasourceLookupService;
    @Mock DatasourceAdminService datasourceAdminService;
    @Mock ApiConnectorLookupService connectorLookupService;
    @Mock ApiSchemaService apiSchemaService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MessageSource messageSource;

    private DefaultAccessRequestService service;

    private final UUID datasourceId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID requesterId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var properties = new AccessProperties(Duration.ofMinutes(5), Duration.ofMinutes(15),
                Duration.ofDays(30), null);
        service = new DefaultAccessRequestService(requestRepository, stateService, viewMapper,
                datasourceLookupService, datasourceAdminService, connectorLookupService,
                apiSchemaService, properties, eventPublisher, messageSource);
        lenient().when(messageSource.getMessage(anyString(), any(), any())).thenReturn("msg");
    }

    private SubmitCommand command(String duration) {
        return new SubmitCommand(organizationId, requesterId, datasourceId, null, true, false, false,
                List.of("public"), null, null, duration, "need access", false);
    }

    private SubmitCommand connectorCommand(List<String> allowedOperations) {
        return new SubmitCommand(organizationId, requesterId, null, connectorId, true, true, false,
                null, null, allowedOperations, "PT4H", "call billing API", false);
    }

    private ApiConnectorRef connectorRef(UUID id, String name) {
        return new ApiConnectorRef(id, name, ApiProtocol.REST, null);
    }

    private ApiOperation operation(String operationId, boolean write) {
        return new ApiOperation(operationId, write ? "POST" : "GET", "/charges", "Charges", write,
                null, null);
    }

    @Test
    void listMineDefaultsToNewestFirstThenIdUnlessASortIsRequested() {
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        when(requestRepository.findAll(ArgumentMatchers.<Specification<AccessGrantRequestEntity>>any(),
                pageable.capture())).thenReturn(Page.empty(Pageable.ofSize(1)));

        service.listMine(organizationId, requesterId, null, PageRequest.of(0, 20));
        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));

        service.listMine(organizationId, requesterId, null, PageRequest.of(0, 20, SortOrder.asc("status")));
        assertThat(pageable.getValue().getSort()).isEqualTo(Sort.by("status"));
    }

    @Test
    void submitRejectsNonRequestableDatasource() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(UUID.randomUUID(), "other")));
        assertThatThrownBy(() -> service.submit(command("PT4H")))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    @Test
    void submitRejectsUnparseableDuration() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(datasourceId, "db")));
        assertThatThrownBy(() -> service.submit(command("4 hours")))
                .isInstanceOf(InvalidAccessDurationException.class);
    }

    @Test
    void submitRejectsDurationBelowMinimum() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(datasourceId, "db")));
        assertThatThrownBy(() -> service.submit(command("PT1M")))
                .isInstanceOf(InvalidAccessDurationException.class);
    }

    @Test
    void submitRejectsDurationAboveMaximum() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(datasourceId, "db")));
        assertThatThrownBy(() -> service.submit(command("P60D")))
                .isInstanceOf(InvalidAccessDurationException.class);
    }

    @Test
    void submitPersistsPendingAndPublishesEvent() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(datasourceId, "db")));
        when(requestRepository.save(any())).thenAnswer(inv -> {
            var e = (AccessGrantRequestEntity) inv.getArgument(0);
            return e;
        });
        when(viewMapper.toView(any())).thenReturn(view());

        var result = service.submit(command("PT4H"));

        assertThat(result.status()).isEqualTo(AccessGrantStatus.PENDING);
        var captor = org.mockito.ArgumentCaptor.forClass(AccessGrantRequestEntity.class);
        verify(requestRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(AccessGrantStatus.PENDING);
        assertThat(captor.getValue().getAllowedSchemas()).containsExactly("public");
        verify(eventPublisher).publishEvent(any(AccessRequestSubmittedEvent.class));
    }

    @Test
    void cancelRejectsUnknownRequest() {
        when(requestRepository.findById(requestId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancel(requestId, requesterId, organizationId))
                .isInstanceOf(AccessRequestNotFoundException.class);
    }

    @Test
    void cancelRejectsForeignRequester() {
        var e = pendingEntity();
        e.setRequesterId(UUID.randomUUID());
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(e));
        assertThatThrownBy(() -> service.cancel(requestId, requesterId, organizationId))
                .isInstanceOf(AccessRequestNotFoundException.class);
        verify(stateService, never()).cancel(any());
    }

    @Test
    void cancelRejectsNonPending() {
        var e = pendingEntity();
        e.setStatus(AccessGrantStatus.APPROVED);
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(e));
        assertThatThrownBy(() -> service.cancel(requestId, requesterId, organizationId))
                .isInstanceOf(AccessRequestNotCancellableException.class);
    }

    @Test
    void cancelDelegatesToStateService() {
        when(requestRepository.findById(requestId)).thenReturn(Optional.of(pendingEntity()));
        service.cancel(requestId, requesterId, organizationId);
        verify(stateService).cancel(requestId);
    }

    @Test
    void listRequestableDatasourcesMapsRefs() {
        when(datasourceLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(new DatasourceRef(datasourceId, "analytics")));
        var options = service.listRequestableDatasources(organizationId);
        assertThat(options).singleElement()
                .satisfies(o -> assertThat(o.name()).isEqualTo("analytics"));
    }

    @Test
    void introspectRequestableDatasourceSchemaDelegatesToSystemIntrospection() {
        var schema = new DatabaseSchemaView(List.of(
                new DatabaseSchemaView.Schema("public", List.of(
                        new DatabaseSchemaView.Table("orders", List.of(), List.of())))));
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId))
                .thenReturn(schema);

        var result = service.introspectRequestableDatasourceSchema(datasourceId, organizationId);

        assertThat(result).isSameAs(schema);
        verify(datasourceAdminService).introspectSchemaForSystem(datasourceId, organizationId);
    }

    @Test
    void introspectRequestableDatasourceSchemaPropagatesNotFound() {
        when(datasourceAdminService.introspectSchemaForSystem(datasourceId, organizationId))
                .thenThrow(new DatasourceNotFoundException(datasourceId));

        assertThatThrownBy(
                () -> service.introspectRequestableDatasourceSchema(datasourceId, organizationId))
                .isInstanceOf(DatasourceNotFoundException.class);
    }

    private AccessGrantRequestEntity pendingEntity() {
        var e = new AccessGrantRequestEntity();
        e.setId(requestId);
        e.setOrganizationId(organizationId);
        e.setRequesterId(requesterId);
        e.setDatasourceId(datasourceId);
        e.setStatus(AccessGrantStatus.PENDING);
        return e;
    }

    private AccessRequestView view() {
        return new AccessRequestView(requestId, organizationId, requesterId, "u@x.io",
                AccessResourceKind.DATASOURCE, datasourceId, "db", null, null, true, false, false,
                List.of("public"), null, null, "PT4H", "need access", false,
                AccessGrantStatus.PENDING, null, null, null, null);
    }

    private AccessRequestView connectorView() {
        return new AccessRequestView(requestId, organizationId, requesterId, "u@x.io",
                AccessResourceKind.API_CONNECTOR, null, null, connectorId, "billing-api", true, true,
                false, null, null, List.of("listCharges"), "PT4H", "call billing API", false,
                AccessGrantStatus.PENDING, null, null, null, null);
    }

    // --- AF-567: connector-targeted requests ----------------------------------------------------

    @Test
    void submitConnectorRejectsNonRequestableConnector() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(UUID.randomUUID(), "other")));

        assertThatThrownBy(() -> service.submit(connectorCommand(null)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void submitConnectorRejectsUnknownOperationIds() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(connectorId, "billing-api")));
        when(apiSchemaService.listOperations(connectorId, organizationId))
                .thenReturn(List.of(operation("listCharges", false)));

        assertThatThrownBy(() -> service.submit(connectorCommand(List.of("listCharges", "nope"))))
                .isInstanceOf(InvalidAccessOperationsException.class);
        verify(requestRepository, never()).save(any());
    }

    @Test
    void submitConnectorPersistsConnectorIdAndOperations() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(connectorId, "billing-api")));
        when(apiSchemaService.listOperations(connectorId, organizationId))
                .thenReturn(List.of(operation("listCharges", false), operation("createCharge", true)));
        when(requestRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(viewMapper.toView(any())).thenReturn(connectorView());

        var result = service.submit(connectorCommand(List.of("listCharges")));

        assertThat(result.status()).isEqualTo(AccessGrantStatus.PENDING);
        var captor = org.mockito.ArgumentCaptor.forClass(AccessGrantRequestEntity.class);
        verify(requestRepository).save(captor.capture());
        assertThat(captor.getValue().getConnectorId()).isEqualTo(connectorId);
        assertThat(captor.getValue().getDatasourceId()).isNull();
        assertThat(captor.getValue().getAllowedOperations()).containsExactly("listCharges");
        verify(eventPublisher).publishEvent(any(AccessRequestSubmittedEvent.class));
        verify(datasourceLookupService, never()).findActiveRefsByOrganization(any());
    }

    @Test
    void submitConnectorSkipsOperationValidationWhenNoAllowList() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(connectorId, "billing-api")));
        when(requestRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(viewMapper.toView(any())).thenReturn(connectorView());

        service.submit(connectorCommand(null));

        verify(apiSchemaService, never()).listOperations(any(), any());
        var captor = org.mockito.ArgumentCaptor.forClass(AccessGrantRequestEntity.class);
        verify(requestRepository).save(captor.capture());
        assertThat(captor.getValue().getAllowedOperations()).isNull();
    }

    @Test
    void listRequestableConnectorsMapsRefs() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(connectorId, "billing-api")));

        var options = service.listRequestableConnectors(organizationId);

        assertThat(options).singleElement().satisfies(o -> {
            assertThat(o.id()).isEqualTo(connectorId);
            assertThat(o.name()).isEqualTo("billing-api");
            assertThat(o.protocol()).isEqualTo("REST");
        });
    }

    @Test
    void listRequestableConnectorOperationsRejectsNonRequestableConnector() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of());

        assertThatThrownBy(
                () -> service.listRequestableConnectorOperations(connectorId, organizationId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verify(apiSchemaService, never()).listOperations(any(), any());
    }

    @Test
    void listRequestableConnectorOperationsMapsCatalog() {
        when(connectorLookupService.findActiveRefsByOrganization(organizationId))
                .thenReturn(List.of(connectorRef(connectorId, "billing-api")));
        when(apiSchemaService.listOperations(connectorId, organizationId))
                .thenReturn(List.of(operation("createCharge", true)));

        var options = service.listRequestableConnectorOperations(connectorId, organizationId);

        assertThat(options).singleElement().satisfies(o -> {
            assertThat(o.operationId()).isEqualTo("createCharge");
            assertThat(o.verb()).isEqualTo("POST");
            assertThat(o.path()).isEqualTo("/charges");
            assertThat(o.summary()).isEqualTo("Charges");
            assertThat(o.write()).isTrue();
        });
    }
}
