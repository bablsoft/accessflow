package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiBodyType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateAccessDeniedException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateChangeType;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNameAlreadyExistsException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService.CreateApiCallTemplateCommand;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateService.UpdateApiCallTemplateCommand;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVersionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiRequestValidationException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiCallTemplateEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateVersionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiCallTemplateVersionRepository.LatestVersion;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultApiCallTemplateServiceTest {

    private static final long MAX_BODY = 16;

    private final UUID org = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();

    private ApiCallTemplateRepository templateRepository;
    private ApiCallTemplateVersionRepository versionRepository;
    private ApiCallTemplateVersionRecorder versionRecorder;
    private ApiConnectorRepository connectorRepository;
    private ApiSchemaService schemaService;
    private UserQueryService userQueryService;
    private DefaultApiCallTemplateService service;

    @BeforeEach
    void setUp() {
        templateRepository = mock(ApiCallTemplateRepository.class);
        versionRepository = mock(ApiCallTemplateVersionRepository.class);
        versionRecorder = mock(ApiCallTemplateVersionRecorder.class);
        connectorRepository = mock(ApiConnectorRepository.class);
        schemaService = mock(ApiSchemaService.class);
        userQueryService = mock(UserQueryService.class);
        service = new DefaultApiCallTemplateService(templateRepository, versionRepository, versionRecorder,
                connectorRepository, schemaService, userQueryService,
                new ApigovRequestProperties(MAX_BODY, 0, 0, 0, 0, 0, null, null, 0, null),
                new ApiCallTemplateMapper(JsonMapper.builder().build()));
        var ada = mock(UserView.class);
        when(ada.id()).thenReturn(owner);
        when(ada.displayName()).thenReturn("Ada");
        when(userQueryService.findById(owner)).thenReturn(Optional.of(ada));
        when(userQueryService.findByIds(anyCollection())).thenReturn(List.of(ada));
        when(connectorRepository.findByIdAndOrganizationId(connectorId, org))
                .thenReturn(Optional.of(new ApiConnectorEntity()));
        when(templateRepository.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
    }

    private ApiCallTemplateEntity stored(ApiCallTemplateVisibility visibility) {
        var t = ApiCallTemplateFixtures.template(org, owner, visibility);
        when(templateRepository.findById(t.getId())).thenReturn(Optional.of(t));
        when(templateRepository.findByIdForUpdate(t.getId())).thenReturn(Optional.of(t));
        return t;
    }

    private void nameTakenBy(ApiCallTemplateEntity holder, String name) {
        when(templateRepository.findByOrganizationIdAndOwnerIdAndNameIgnoreCase(org, owner, name))
                .thenReturn(Optional.of(holder));
    }

    private CreateApiCallTemplateCommand create(UUID connector, String operationId, ApiBodyType bodyType,
                                                String body) {
        return new CreateApiCallTemplateCommand(org, owner, connector, "  Weekly orders ", "Open orders",
                Arrays.asList(" finance ", "finance", " ", null, "weekly"), ApiCallTemplateVisibility.TEAM,
                operationId, "GET", "/orders", Map.of("Accept", "application/json"), null, bodyType,
                "text/plain", body, null, "f.bin");
    }

    private static UpdateApiCallTemplateCommand minimalUpdate(String name) {
        return new UpdateApiCallTemplateCommand(null, name, null, null, ApiCallTemplateVisibility.PRIVATE,
                null, "POST", "/invoices", null, null, null, null, null, null, null);
    }

    private static LatestVersion latest(UUID templateId, int number) {
        var latest = mock(LatestVersion.class);
        when(latest.getTemplateId()).thenReturn(templateId);
        when(latest.getVersionNumber()).thenReturn(number);
        return latest;
    }

    private static ApiOperation operation(String id) {
        var operation = mock(ApiOperation.class);
        when(operation.operationId()).thenReturn(id);
        return operation;
    }

    @Test
    void createStoresTheCompositionAndRecordsACreatedSnapshot() {
        when(versionRecorder.recordSnapshot(any(), eq(owner), eq(ApiCallTemplateChangeType.CREATED)))
                .thenReturn(1);

        var view = service.create(create(connectorId, null, null, "hello"));

        assertThat(view.name()).isEqualTo("Weekly orders");
        assertThat(view.tags()).containsExactly("finance", "weekly");
        assertThat(view.bodyType()).isEqualTo(ApiBodyType.RAW);
        assertThat(view.connectorId()).isEqualTo(connectorId);
        assertThat(view.ownerId()).isEqualTo(owner);
        assertThat(view.ownerDisplayName()).isEqualTo("Ada");
        assertThat(view.organizationId()).isEqualTo(org);
        assertThat(view.requestHeaders()).containsEntry("Accept", "application/json");
        assertThat(view.queryParams()).isEmpty();
        assertThat(view.formFields()).isEmpty();
        assertThat(view.versionNumber()).isEqualTo(1);
        assertThat(view.updatedAt()).isEqualTo(view.createdAt());
        verifyNoInteractions(schemaService);
    }

    @Test
    void createRejectsANameTheOwnerAlreadyUses() {
        nameTakenBy(ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.PRIVATE),
                "Weekly orders");

        assertThatThrownBy(() -> service.create(create(null, null, null, null)))
                .isInstanceOf(ApiCallTemplateNameAlreadyExistsException.class);
        verify(templateRepository, never()).saveAndFlush(any());
    }

    @Test
    void aNameLostToARaceIsTheSameConflict() {
        when(templateRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("x",
                new RuntimeException("violates unique constraint \"uq_api_call_templates_org_owner_name_ci\"")));

        assertThatThrownBy(() -> service.create(create(null, null, null, null)))
                .isInstanceOf(ApiCallTemplateNameAlreadyExistsException.class);
        verifyNoInteractions(versionRecorder);
    }

    @Test
    void anyOtherIntegrityViolationKeepsItsIdentity() {
        when(templateRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("x", new RuntimeException("some_fk")))
                .thenThrow(new DataIntegrityViolationException("x", new RuntimeException()));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.create(create(null, null, null, null)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void createRejectsAConnectorOutsideTheOrganization() {
        assertThatThrownBy(() -> service.create(create(UUID.randomUUID(), null, null, null)))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void theOperationIsCheckedOnlyAgainstAPinnedConnectorsCatalog() {
        var catalog = List.of(operation("listOrders"));
        when(schemaService.listOperations(connectorId, org)).thenReturn(catalog);

        assertThat(service.create(create(connectorId, "listOrders", null, null)).operationId())
                .isEqualTo("listOrders");
        assertThat(service.create(create(null, "anything", null, null)).operationId()).isEqualTo("anything");
        assertThatThrownBy(() -> service.create(create(connectorId, "gone", null, null)))
                .isInstanceOf(ApiRequestValidationException.class);
    }

    @Test
    void createRejectsAnOversizedBody() {
        for (var type : List.of(ApiBodyType.RAW, ApiBodyType.NONE)) {
            assertThatThrownBy(() -> service.create(create(null, null, type, "x".repeat(17))))
                    .isInstanceOf(ApiRequestValidationException.class);
        }
    }

    @Test
    void getReturnsAVisibleTemplateWithItsLatestVersionNumber() {
        var team = stored(ApiCallTemplateVisibility.TEAM);
        var latest = latest(team.getId(), 7);
        when(versionRepository.findLatestVersionNumbers(List.of(team.getId()))).thenReturn(List.of(latest));

        assertThat(service.get(team.getId(), org, other).versionNumber()).isEqualTo(7);

        var secret = stored(ApiCallTemplateVisibility.PRIVATE);
        assertThatThrownBy(() -> service.get(secret.getId(), org, other))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
    }

    @Test
    void updateReplacesEveryFieldAndClearsTheOmittedOnes() {
        var t = stored(ApiCallTemplateVisibility.TEAM);
        when(versionRecorder.recordSnapshot(t, owner, ApiCallTemplateChangeType.UPDATED)).thenReturn(2);

        var view = service.update(t.getId(), org, owner, minimalUpdate("Invoices"));

        assertThat(view.name()).isEqualTo("Invoices");
        assertThat(view.verb()).isEqualTo("POST");
        assertThat(view.requestPath()).isEqualTo("/invoices");
        assertThat(view.visibility()).isEqualTo(ApiCallTemplateVisibility.PRIVATE);
        assertThat(view.bodyType()).isEqualTo(ApiBodyType.RAW);
        assertThat(view.versionNumber()).isEqualTo(2);
        assertThat(view.updatedAt()).isAfter(ApiCallTemplateFixtures.CREATED);
        assertThat(view.createdAt()).isEqualTo(ApiCallTemplateFixtures.CREATED);
        assertThat(view.connectorId()).isNull();
        assertThat(view.description()).isNull();
        assertThat(view.tags()).isEmpty();
        assertThat(view.operationId()).isNull();
        assertThat(view.requestHeaders()).isEmpty();
        assertThat(view.queryParams()).isEmpty();
        assertThat(view.requestContentType()).isNull();
        assertThat(view.requestBody()).isNull();
        assertThat(view.formFields()).isEmpty();
        assertThat(view.binaryFilename()).isNull();
    }

    @Test
    void updateKeepsItsOwnNameButNotAnotherTemplates() {
        var t = stored(ApiCallTemplateVisibility.TEAM);
        nameTakenBy(t, "WEEKLY orders");
        assertThat(service.update(t.getId(), org, owner, minimalUpdate("WEEKLY orders")).name())
                .isEqualTo("WEEKLY orders");

        nameTakenBy(ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.TEAM), "Taken");
        assertThatThrownBy(() -> service.update(t.getId(), org, owner, minimalUpdate("Taken")))
                .isInstanceOf(ApiCallTemplateNameAlreadyExistsException.class);
    }

    @Test
    void onlyTheOwnerMayUpdateDeleteOrRestoreATeamTemplate() {
        var id = stored(ApiCallTemplateVisibility.TEAM).getId();

        assertThatThrownBy(() -> service.update(id, org, other, minimalUpdate("x")))
                .isInstanceOf(ApiCallTemplateAccessDeniedException.class);
        assertThatThrownBy(() -> service.delete(id, org, other))
                .isInstanceOf(ApiCallTemplateAccessDeniedException.class);
        assertThatThrownBy(() -> service.restoreVersion(id, UUID.randomUUID(), org, other))
                .isInstanceOf(ApiCallTemplateAccessDeniedException.class);
        verify(templateRepository, never()).saveAndFlush(any());
        verify(templateRepository, never()).delete(any(ApiCallTemplateEntity.class));
        verifyNoInteractions(versionRecorder);
    }

    @Test
    void deleteReturnsTheTemplateAsItWas() {
        var t = stored(ApiCallTemplateVisibility.PRIVATE);
        var latest = latest(t.getId(), 3);
        when(versionRepository.findLatestVersionNumbers(List.of(t.getId()))).thenReturn(List.of(latest));

        var view = service.delete(t.getId(), org, owner);

        assertThat(view.versionNumber()).isEqualTo(3);
        assertThat(view.connectorId()).isEqualTo(t.getConnectorId());
        verify(templateRepository).delete(t);
    }

    @Test
    void restoreAppliesTheSnapshotAndRecordsARestoredVersion() {
        var t = stored(ApiCallTemplateVisibility.PRIVATE);
        var version = ApiCallTemplateFixtures.version(t, 1);
        version.setName("Old name");
        version.setVisibility(ApiCallTemplateVisibility.TEAM);
        version.setConnectorId(connectorId);
        when(versionRecorder.requireVersion(t.getId(), version.getId())).thenReturn(version);
        when(versionRecorder.recordSnapshot(t, owner, ApiCallTemplateChangeType.RESTORED)).thenReturn(4);

        var view = service.restoreVersion(t.getId(), version.getId(), org, owner);

        assertThat(view.name()).isEqualTo("Old name");
        assertThat(view.visibility()).isEqualTo(ApiCallTemplateVisibility.TEAM);
        assertThat(view.connectorId()).isEqualTo(connectorId);
        assertThat(view.versionNumber()).isEqualTo(4);
        assertThat(view.updatedAt()).isAfter(ApiCallTemplateFixtures.CREATED);
    }

    @Test
    void restoreUnpinsAConnectorThatNoLongerExists() {
        var t = stored(ApiCallTemplateVisibility.PRIVATE);
        var deleted = ApiCallTemplateFixtures.version(t, 1);
        when(versionRecorder.requireVersion(t.getId(), deleted.getId())).thenReturn(deleted);
        assertThat(service.restoreVersion(t.getId(), deleted.getId(), org, owner).connectorId()).isNull();

        var unpinned = ApiCallTemplateFixtures.version(t, 2);
        unpinned.setConnectorId(null);
        when(versionRecorder.requireVersion(t.getId(), unpinned.getId())).thenReturn(unpinned);
        assertThat(service.restoreVersion(t.getId(), unpinned.getId(), org, owner).connectorId()).isNull();
    }

    @Test
    void restoreRejectsAnUnknownVersionAndATakenName() {
        var t = stored(ApiCallTemplateVisibility.PRIVATE);
        var unknown = UUID.randomUUID();
        when(versionRecorder.requireVersion(t.getId(), unknown))
                .thenThrow(new ApiCallTemplateVersionNotFoundException(t.getId(), unknown));
        assertThatThrownBy(() -> service.restoreVersion(t.getId(), unknown, org, owner))
                .isInstanceOf(ApiCallTemplateVersionNotFoundException.class);

        var version = ApiCallTemplateFixtures.version(t, 1);
        version.setName("Taken");
        when(versionRecorder.requireVersion(t.getId(), version.getId())).thenReturn(version);
        nameTakenBy(ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.TEAM), "Taken");
        assertThatThrownBy(() -> service.restoreVersion(t.getId(), version.getId(), org, owner))
                .isInstanceOf(ApiCallTemplateNameAlreadyExistsException.class);
        verify(templateRepository, never()).saveAndFlush(any());
        verify(versionRecorder, never()).recordSnapshot(any(), any(), any());
    }

    @Test
    void listIgnoresTheCallersSortAndFillsNamesAndVersionNumbers() {
        var mine = ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.PRIVATE);
        var theirs = ApiCallTemplateFixtures.template(org, other, ApiCallTemplateVisibility.TEAM);
        when(templateRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(i -> new PageImpl<>(List.of(mine, theirs), i.getArgument(1), 12));
        var latest = latest(mine.getId(), 5);
        when(versionRepository.findLatestVersionNumbers(List.of(mine.getId(), theirs.getId())))
                .thenReturn(List.of(latest));

        var page = service.list(org, owner, null, new PageRequest(2, 5,
                List.of(new SortOrder("bogus", SortOrder.Direction.ASC))));

        assertThat(page.content()).extracting(v -> v.ownerDisplayName()).containsExactly("Ada", null);
        assertThat(page.content()).extracting(v -> v.versionNumber()).containsExactly(5, 0);
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(5);
        assertThat(page.totalElements()).isEqualTo(12);
        assertThat(page.totalPages()).isEqualTo(3);
        var pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(templateRepository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id")));
    }

    @Test
    void anEmptyPageNeedsNoFurtherLookups() {
        when(templateRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(i -> new PageImpl<>(List.of(), i.getArgument(1), 0));

        assertThat(service.list(org, owner, null, PageRequest.of(0, 20)).content()).isEmpty();

        verifyNoInteractions(versionRepository);
        verify(userQueryService, never()).findByIds(anyCollection());
        verify(templateRepository, never()).findByOrganizationIdAndOwnerIdAndNameIgnoreCase(any(), any(),
                anyString());
    }
}
