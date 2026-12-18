package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiAuthMethod;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotRefreshableException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.api.OperationFilter;
import com.bablsoft.accessflow.apigov.api.ParsedApiSchema;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
import com.bablsoft.accessflow.apigov.internal.schema.OperationFilterMatcher;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaParserRegistry;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaSourceFetcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiSchemaServiceTest {

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiSchemaRepository schemaRepository;
    @Mock private SchemaParserRegistry parserRegistry;
    @Mock private SchemaSourceFetcher sourceFetcher;

    private DefaultApiSchemaService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new DefaultApiSchemaService(connectorRepository, schemaRepository, parserRegistry,
                new OperationFilterMatcher(), sourceFetcher, new ApiSchemaCatalogCodec(JsonMapper.builder().build()));
    }

    private void connectorExists() {
        var entity = new ApiConnectorEntity();
        entity.setId(connectorId);
        entity.setOrganizationId(orgId);
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(entity));
    }

    @Test
    void uploadParsesAndPersistsCatalog() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), any())).thenReturn(new ParsedApiSchema(List.of(
                new ApiOperation("listPets", "GET", "/pets", null, false, null, null),
                new ApiOperation("createPet", "POST", "/pets", null, true, null, null))));
        when(schemaRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", null,
                OperationFilter.EMPTY, null);

        assertThat(view.operationCount()).isEqualTo(2);
        assertThat(view.totalOperationCount()).isEqualTo(2);
        assertThat(view.operationFilter().isEmpty()).isTrue();
        assertThat(view.schemaType()).isEqualTo(ApiSchemaType.OPENAPI);
    }

    @Test
    void uploadAppliesFilterToOperationCountAndPersistsFullCatalog() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), any())).thenReturn(new ParsedApiSchema(List.of(
                new ApiOperation("listPets", "GET", "/pets", null, false, null, null),
                new ApiOperation("internalSync", "POST", "/internal/sync", null, true, null, null))));
        var saved = new java.util.concurrent.atomic.AtomicReference<ApiSchemaEntity>();
        when(schemaRepository.save(any())).thenAnswer(i -> {
            saved.set(i.getArgument(0));
            return i.getArgument(0);
        });
        var filter = new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false);

        var view = service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", null, filter, null);

        assertThat(view.operationCount()).isEqualTo(1);         // post-filter kept count
        assertThat(view.totalOperationCount()).isEqualTo(2);    // full catalog
        assertThat(view.operationFilter().excludePaths()).containsExactly("/internal/**");
        // parsed_operations keeps the complete catalog, operation_filter is persisted.
        assertThat(saved.get().getParsedOperations()).contains("internalSync");
        assertThat(saved.get().getOperationFilter()).contains("/internal/**");
    }

    @Test
    void uploadPersistsTheParserSanitizedContentAndDetectedAuthMethod() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.POSTMAN_COLLECTION), any())).thenReturn(new ParsedApiSchema(
                List.of(new ApiOperation("ping", "GET", "/ping", null, false, null, null)),
                ApiAuthMethod.BEARER_TOKEN, "{\"redacted\":true}"));
        var saved = new java.util.concurrent.atomic.AtomicReference<ApiSchemaEntity>();
        when(schemaRepository.save(any())).thenAnswer(i -> {
            saved.set(i.getArgument(0));
            return i.getArgument(0);
        });

        var view = service.upload(connectorId, orgId, ApiSchemaType.POSTMAN_COLLECTION,
                "{\"token\":\"SUPER-SECRET\"}", null, OperationFilter.EMPTY, null);

        // The uploaded document is never what gets stored when the parser redacted it.
        assertThat(saved.get().getRawContent()).isEqualTo("{\"redacted\":true}").doesNotContain("SUPER-SECRET");
        assertThat(saved.get().getDetectedAuthMethod()).isEqualTo(ApiAuthMethod.BEARER_TOKEN);
        assertThat(view.detectedAuthMethod()).isEqualTo(ApiAuthMethod.BEARER_TOKEN);
    }

    @Test
    void uploadStoresTheOriginalDocumentWhenTheParserDidNotSanitize() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), any())).thenReturn(new ParsedApiSchema(
                List.of(new ApiOperation("listPets", "GET", "/pets", null, false, null, null))));
        var saved = new java.util.concurrent.atomic.AtomicReference<ApiSchemaEntity>();
        when(schemaRepository.save(any())).thenAnswer(i -> {
            saved.set(i.getArgument(0));
            return i.getArgument(0);
        });

        var view = service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", null,
                OperationFilter.EMPTY, null);

        assertThat(saved.get().getRawContent()).isEqualTo("spec");
        assertThat(saved.get().getDetectedAuthMethod()).isNull();
        assertThat(view.detectedAuthMethod()).isNull();
    }

    @Test
    void uploadFetchesFromSourceUrlWhenRawContentBlank() {
        connectorExists();
        when(sourceFetcher.fetch(eq("https://example.test/spec"), theConnector())).thenReturn("fetched-spec");
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), eq("fetched-spec")))
                .thenReturn(new ParsedApiSchema(
                        List.of(new ApiOperation("listPets", "GET", "/pets", null, false, null, null))));
        when(schemaRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        var view = service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "", "https://example.test/spec",
                OperationFilter.EMPTY, 60);

        assertThat(view.operationCount()).isEqualTo(1);
        assertThat(view.refreshIntervalMinutes()).isEqualTo(60);
        assertThat(view.sourceUrl()).isEqualTo("https://example.test/spec");
    }

    @Test
    void uploadPropagatesFetchFailure() {
        connectorExists();
        when(sourceFetcher.fetch(eq("ftp://x/s"), theConnector())).thenThrow(new ApiSchemaFetchException("Schema URL must be http(s)"));

        assertThatThrownBy(() -> service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, null, "ftp://x/s",
                OperationFilter.EMPTY, null))
                .isInstanceOf(ApiSchemaFetchException.class);
    }

    @Test
    void uploadRejectsRefreshIntervalWithoutSourceUrl() {
        connectorExists();

        assertThatThrownBy(() -> service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", " ",
                OperationFilter.EMPTY, 30))
                .isInstanceOf(ApiSchemaNotRefreshableException.class);
        verifyNoInteractions(parserRegistry, schemaRepository);
    }

    @Test
    void uploadDoesNotFetchWhenContentIsGiven() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), eq("spec"))).thenReturn(new ParsedApiSchema(List.of()));
        when(schemaRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", "https://example.test/spec",
                OperationFilter.EMPTY, null);

        verifyNoInteractions(sourceFetcher);
    }

    @Test
    void previewFilterFetchesFromSourceUrlWhenRawContentBlank() {
        connectorExists();
        when(sourceFetcher.fetch(eq("https://example.test/spec"), theConnector())).thenReturn("fetched-spec");
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), eq("fetched-spec"))).thenReturn(new ParsedApiSchema(
                List.of(new ApiOperation("listPets", "GET", "/pets", null, false, null, null))));

        var preview = service.previewFilter(connectorId, orgId, ApiSchemaType.OPENAPI, null,
                "https://example.test/spec", null);

        assertThat(preview.keptCount()).isEqualTo(1);
    }

    @Test
    void uploadRejectsUnknownConnector() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.upload(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", null,
                OperationFilter.EMPTY, null))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void listOperationsReadsCachedCatalogFromLatestSchema() {
        connectorExists();
        var schema = new ApiSchemaEntity();
        schema.setParsedOperations("[{\"operationId\":\"ping\",\"verb\":\"GET\",\"path\":\"/ping\","
                + "\"summary\":null,\"write\":false,\"requestSchema\":null,\"responseSchema\":null}]");
        when(schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(connectorId))
                .thenReturn(Optional.of(schema));

        var ops = service.listOperations(connectorId, orgId);

        assertThat(ops).hasSize(1);
        assertThat(ops.get(0).operationId()).isEqualTo("ping");
    }

    @Test
    void listOperationsAppliesStoredFilterOnRead() {
        connectorExists();
        var schema = new ApiSchemaEntity();
        schema.setParsedOperations("["
                + "{\"operationId\":\"ping\",\"verb\":\"GET\",\"path\":\"/ping\",\"write\":false},"
                + "{\"operationId\":\"internalSync\",\"verb\":\"POST\",\"path\":\"/internal/sync\",\"write\":true}]");
        schema.setOperationFilter("{\"excludePaths\":[\"/internal/**\"],\"excludeDeprecated\":false}");
        when(schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(connectorId))
                .thenReturn(Optional.of(schema));

        var ops = service.listOperations(connectorId, orgId);

        assertThat(ops).extracting(ApiOperation::operationId).containsExactly("ping");
    }

    @Test
    void updateFilterRecomputesCountFromStoredCatalog() {
        connectorExists();
        var schemaId = UUID.randomUUID();
        var schema = new ApiSchemaEntity();
        schema.setId(schemaId);
        schema.setConnectorId(connectorId);
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        schema.setParsedOperations("["
                + "{\"operationId\":\"ping\",\"verb\":\"GET\",\"path\":\"/ping\",\"write\":false},"
                + "{\"operationId\":\"internalSync\",\"verb\":\"POST\",\"path\":\"/internal/sync\",\"write\":true}]");
        when(schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId)).thenReturn(Optional.of(schema));
        when(schemaRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        var filter = new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false);

        var view = service.updateFilter(connectorId, orgId, schemaId, filter);

        assertThat(view.operationCount()).isEqualTo(1);
        assertThat(view.totalOperationCount()).isEqualTo(2);
        assertThat(schema.getOperationFilter()).contains("/internal/**");
    }

    @Test
    void viewExposesRefreshAndRevisionColumns() {
        connectorExists();
        var schema = new ApiSchemaEntity();
        schema.setId(UUID.randomUUID());
        schema.setConnectorId(connectorId);
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        var revisionId = UUID.randomUUID();
        var refreshedAt = Instant.parse("2026-11-01T10:00:00Z");
        schema.setRefreshIntervalMinutes(30);
        schema.setCurrentRevisionId(revisionId);
        schema.setLastRefreshAt(refreshedAt);
        schema.setLastRefreshError("timeout");
        when(schemaRepository.findByConnectorIdOrderByCreatedAtDesc(connectorId)).thenReturn(List.of(schema));

        var view = service.list(connectorId, orgId).get(0);

        assertThat(view.refreshIntervalMinutes()).isEqualTo(30);
        assertThat(view.currentRevisionId()).isEqualTo(revisionId);
        assertThat(view.lastRefreshAt()).isEqualTo(refreshedAt);
        assertThat(view.lastRefreshError()).isEqualTo("timeout");
    }

    @Test
    void viewLeavesRefreshColumnsNullByDefault() {
        connectorExists();
        var schema = new ApiSchemaEntity();
        schema.setId(UUID.randomUUID());
        schema.setConnectorId(connectorId);
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        when(schemaRepository.findByConnectorIdOrderByCreatedAtDesc(connectorId)).thenReturn(List.of(schema));

        var view = service.list(connectorId, orgId).get(0);

        assertThat(view.refreshIntervalMinutes()).isNull();
        assertThat(view.currentRevisionId()).isNull();
        assertThat(view.lastRefreshAt()).isNull();
        assertThat(view.lastRefreshError()).isNull();
    }

    @Test
    void updateFilterRejectsUnknownSchema() {
        connectorExists();
        var schemaId = UUID.randomUUID();
        when(schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateFilter(connectorId, orgId, schemaId, OperationFilter.EMPTY))
                .isInstanceOf(ApiSchemaNotFoundException.class);
    }

    @Test
    void previewFilterReportsCountsWithoutPersisting() {
        connectorExists();
        when(parserRegistry.parse(eq(ApiSchemaType.OPENAPI), any())).thenReturn(new ParsedApiSchema(List.of(
                new ApiOperation("listPets", "GET", "/pets", null, false, null, null),
                new ApiOperation("internalSync", "POST", "/internal/sync", null, true, null, null))));
        var filter = new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false);

        var preview = service.previewFilter(connectorId, orgId, ApiSchemaType.OPENAPI, "spec", null, filter);

        assertThat(preview.totalCount()).isEqualTo(2);
        assertThat(preview.keptCount()).isEqualTo(1);
        assertThat(preview.excluded()).extracting(ApiOperation::operationId).containsExactly("internalSync");
        org.mockito.Mockito.verify(schemaRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void listOperationsEmptyWhenNoSchema() {
        connectorExists();
        when(schemaRepository.findFirstByConnectorIdOrderByCreatedAtDesc(connectorId))
                .thenReturn(Optional.empty());

        assertThat(service.listOperations(connectorId, orgId)).isEmpty();
    }

    @Test
    void deleteRejectsUnknownSchema() {
        connectorExists();
        var schemaId = UUID.randomUUID();
        when(schemaRepository.findByIdAndConnectorId(schemaId, connectorId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaNotFoundException.class);
    }

    @Test
    void deleteRemovesSchema() {
        connectorExists();
        var schemaId = UUID.randomUUID();
        var schema = new ApiSchemaEntity();
        schema.setId(schemaId);
        schema.setConnectorId(connectorId);
        when(schemaRepository.findByIdAndConnectorId(schemaId, connectorId)).thenReturn(Optional.of(schema));

        service.delete(connectorId, orgId, schemaId);

        verify(schemaRepository).delete(schema);
    }

    /** The fetch must receive the connector the service loaded, so its TLS context applies (#1406). */
    private ApiConnectorEntity theConnector() {
        return argThat(connector -> connector != null && connectorId.equals(connector.getId()));
    }
}
