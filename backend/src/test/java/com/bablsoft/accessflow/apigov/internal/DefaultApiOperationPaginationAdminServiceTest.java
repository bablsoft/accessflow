package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiOperationPaginationView;
import com.bablsoft.accessflow.apigov.api.ApiPaginationConfig;
import com.bablsoft.accessflow.apigov.api.ApiPaginationSource;
import com.bablsoft.accessflow.apigov.api.ApiPaginationStrategy;
import com.bablsoft.accessflow.apigov.api.ApiProtocol;
import com.bablsoft.accessflow.apigov.api.ApiSchemaService;
import com.bablsoft.accessflow.apigov.api.InvalidApiPaginationConfigException;
import com.bablsoft.accessflow.apigov.api.ResolvedApiPagination;
import com.bablsoft.accessflow.apigov.internal.config.ApigovRequestProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiOperationPaginationEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiOperationPaginationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.StaticMessageSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiOperationPaginationAdminServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private static final ApiPaginationConfig OWN = new ApiPaginationConfig(ApiPaginationStrategy.CURSOR, "next",
            "cursor", null, null, null, "data", null);
    private static final ApiPaginationConfig DEFAULT = new ApiPaginationConfig(ApiPaginationStrategy.LINK_HEADER,
            null, null, null, null, null, null, 5);

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiOperationPaginationRepository paginationRepository;
    @Mock private ApiSchemaService schemaService;

    private final ApiPaginationConfigCodec codec = new ApiPaginationConfigCodec(JsonMapper.builder().build());
    private final UUID orgId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final ApiConnectorEntity connector = new ApiConnectorEntity();

    private DefaultApiOperationPaginationAdminService service;

    @BeforeEach
    void setUp() {
        var messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        service = new DefaultApiOperationPaginationAdminService(connectorRepository, paginationRepository,
                schemaService, codec, new ApiPaginationConfigValidator(
                        new ApigovRequestProperties(1L, 1L, 1L, 1, 1, 1, null, null, 0, null), messages),
                Clock.fixed(NOW, ZoneOffset.UTC));
        connector.setId(connectorId);
        connector.setOrganizationId(orgId);
        connector.setProtocol(ApiProtocol.REST);
        lenient().when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId))
                .thenReturn(Optional.of(connector));
        lenient().when(connectorRepository.findByIdForUpdate(connectorId)).thenReturn(Optional.of(connector));
        lenient().when(schemaService.listOperations(connectorId, orgId)).thenReturn(List.of(
                new ApiOperation("GET /users/{id}", "GET", "/users/{id}", null, false, null, null),
                new ApiOperation("createUser", "POST", "/users", null, true, null, null)));
        lenient().when(paginationRepository.findByConnectorIdAndOperationId(any(), any()))
                .thenReturn(Optional.empty());
        lenient().when(paginationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private ApiOperationPaginationEntity stored(String operationId, String config) {
        var entity = new ApiOperationPaginationEntity();
        entity.setId(UUID.randomUUID());
        entity.setConnectorId(connectorId);
        entity.setOperationId(operationId);
        entity.setConfig(config);
        entity.setCreatedAt(NOW.minusSeconds(60));
        entity.setUpdatedAt(NOW.minusSeconds(60));
        lenient().when(paginationRepository.findByConnectorIdAndOperationId(connectorId, operationId))
                .thenReturn(Optional.of(entity));
        return entity;
    }

    @Test
    void theOperationsOwnConfigWinsOverTheDefault() {
        connector.setPaginationDefaults(codec.write(DEFAULT));
        stored("GET /users/{id}", codec.write(OWN));

        assertThat(service.resolve(connectorId, orgId, "GET /users/{id}"))
                .isEqualTo(new ResolvedApiPagination(OWN, ApiPaginationSource.OPERATION));
    }

    @Test
    void theDefaultAppliesToReadsOnly() {
        connector.setPaginationDefaults(codec.write(DEFAULT));

        assertThat(service.resolve(connectorId, orgId, "GET /users/{id}"))
                .isEqualTo(new ResolvedApiPagination(DEFAULT, ApiPaginationSource.CONNECTOR));
        assertThat(service.resolve(connectorId, orgId, "createUser")).isEqualTo(ResolvedApiPagination.NONE);
        assertThat(service.resolve(connectorId, orgId, "unknown")).isEqualTo(ResolvedApiPagination.NONE);
    }

    @ParameterizedTest
    @EnumSource(value = ApiProtocol.class, mode = EnumSource.Mode.EXCLUDE, names = "REST")
    void theDefaultAppliesToRestConnectorsOnly(ApiProtocol protocol) {
        connector.setProtocol(protocol);
        connector.setPaginationDefaults(codec.write(DEFAULT));

        assertThat(service.resolve(connectorId, orgId, "GET /users/{id}")).isEqualTo(ResolvedApiPagination.NONE);
        assertThat(service.resolveAll(connectorId, orgId).values()).containsOnly(ResolvedApiPagination.NONE);
    }

    @Test
    void aWriteIsPaginatedOnlyByItsOwnConfig() {
        stored("createUser", codec.write(OWN));

        assertThat(service.resolve(connectorId, orgId, "createUser").source())
                .isEqualTo(ApiPaginationSource.OPERATION);
    }

    @Test
    void withoutAnyConfigTheCatalogIsNotRead() {
        assertThat(service.resolve(connectorId, orgId, "createUser")).isEqualTo(ResolvedApiPagination.NONE);
        assertThat(service.resolve(connectorId, orgId, " ")).isEqualTo(ResolvedApiPagination.NONE);
        assertThat(service.resolve(connectorId, orgId, null)).isEqualTo(ResolvedApiPagination.NONE);

        verifyNoInteractions(schemaService);
    }

    @Test
    void anUnreadableOwnConfigRunsAsASingleCall() {
        connector.setPaginationDefaults(codec.write(DEFAULT));
        stored("GET /users/{id}", "{}");

        assertThat(service.resolve(connectorId, orgId, "GET /users/{id}")).isEqualTo(ResolvedApiPagination.NONE);
    }

    @Test
    void resolveAllAgreesWithResolve() {
        connector.setPaginationDefaults(codec.write(DEFAULT));
        var own = stored("createUser", codec.write(OWN));
        when(paginationRepository.findByConnectorId(connectorId)).thenReturn(List.of(own));

        var all = service.resolveAll(connectorId, orgId);

        assertThat(all).containsOnlyKeys("GET /users/{id}", "createUser");
        all.forEach((operation, resolved) ->
                assertThat(resolved).isEqualTo(service.resolve(connectorId, orgId, operation)));
    }

    @Test
    void resolveAllLeavesAWriteWithoutTheDefault() {
        connector.setPaginationDefaults(codec.write(DEFAULT));

        assertThat(service.resolveAll(connectorId, orgId).get("createUser")).isEqualTo(ResolvedApiPagination.NONE);
    }

    @Test
    void listMarksOperationsThatLeftTheCatalog() {
        var gone = stored("oldOperation", codec.write(OWN));
        var present = stored("createUser", codec.write(DEFAULT));
        when(paginationRepository.findByConnectorId(connectorId)).thenReturn(List.of(gone, present));

        assertThat(service.list(connectorId, orgId))
                .extracting(ApiOperationPaginationView::operationId, ApiOperationPaginationView::orphaned)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("createUser", false),
                        org.assertj.core.groups.Tuple.tuple("oldOperation", true));
    }

    @Test
    void upsertCreatesThenReplaces() {
        var created = service.upsert(connectorId, orgId, "GET /users/{id}", OWN);

        assertThat(created.config()).isEqualTo(OWN);
        assertThat(created.createdAt()).isEqualTo(NOW);
        assertThat(created.orphaned()).isFalse();

        var existing = stored("GET /users/{id}", codec.write(OWN));
        var replaced = service.upsert(connectorId, orgId, "GET /users/{id}", DEFAULT);

        assertThat(replaced.id()).isEqualTo(existing.getId());
        assertThat(replaced.config()).isEqualTo(DEFAULT);
        assertThat(replaced.createdAt()).isEqualTo(NOW.minusSeconds(60));
        assertThat(replaced.updatedAt()).isEqualTo(NOW);
    }

    @Test
    void upsertRefusesAnUnknownOrMissingOperation() {
        assertThatThrownBy(() -> service.upsert(connectorId, orgId, "typo", OWN))
                .isInstanceOf(InvalidApiPaginationConfigException.class)
                .hasMessage("error.api_pagination.operation_unknown");
        assertThatThrownBy(() -> service.upsert(connectorId, orgId, " ", OWN))
                .isInstanceOf(InvalidApiPaginationConfigException.class)
                .hasMessage("error.api_pagination.operation_required");
        verify(paginationRepository, never()).save(any());
    }

    @Test
    void upsertAcceptsAnyOperationWhenTheConnectorHasNoSchema() {
        when(schemaService.listOperations(connectorId, orgId)).thenReturn(List.of());

        assertThat(service.upsert(connectorId, orgId, "anything", OWN).orphaned()).isTrue();
    }

    @Test
    void upsertRefusesAnInvalidConfig() {
        assertThatThrownBy(() -> service.upsert(connectorId, orgId, "createUser", ApiPaginationConfig.EMPTY))
                .isInstanceOf(InvalidApiPaginationConfigException.class);
        verify(paginationRepository, never()).save(any());
    }

    @Test
    void deleteReportsWhetherThereWasAConfig() {
        assertThat(service.delete(connectorId, orgId, "createUser")).isFalse();

        var entity = stored("createUser", codec.write(OWN));
        assertThat(service.delete(connectorId, orgId, "createUser")).isTrue();
        verify(paginationRepository).delete(entity);
    }

    @Test
    void aConnectorOfAnotherOrganizationIsNotFound() {
        var foreign = UUID.randomUUID();

        assertThatThrownBy(() -> service.resolve(connectorId, foreign, "x"))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        assertThatThrownBy(() -> service.resolveAll(connectorId, foreign))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        assertThatThrownBy(() -> service.list(connectorId, foreign))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        assertThatThrownBy(() -> service.upsert(connectorId, foreign, "x", OWN))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        assertThatThrownBy(() -> service.delete(connectorId, foreign, "x"))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }
}
