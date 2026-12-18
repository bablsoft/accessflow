package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftKind;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftStatus;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotRefreshableException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaParseException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionAlreadyAcceptedException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.api.OperationFilter;
import com.bablsoft.accessflow.apigov.api.ParsedApiSchema;
import com.bablsoft.accessflow.apigov.events.ApiSchemaDriftDetectedEvent;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiConnectorEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaDriftFindingEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.entity.ApiSchemaRevisionEntity;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorGroupPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorUserPermissionRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaDriftFindingRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRepository;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiSchemaRevisionRepository;
import com.bablsoft.accessflow.apigov.internal.schema.OperationCatalogDiff;
import com.bablsoft.accessflow.apigov.internal.schema.OperationFilterMatcher;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaParserRegistry;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaSourceFetcher;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiSchemaRevisionServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-06T10:00:00Z");
    private static final String URL = "https://example.test/openapi.json";

    @Mock private ApiConnectorRepository connectorRepository;
    @Mock private ApiSchemaRepository schemaRepository;
    @Mock private ApiSchemaRevisionRepository revisionRepository;
    @Mock private ApiSchemaDriftFindingRepository findingRepository;
    @Mock private ApiConnectorUserPermissionRepository userPermissionRepository;
    @Mock private ApiConnectorGroupPermissionRepository groupPermissionRepository;
    @Mock private SchemaSourceFetcher sourceFetcher;
    @Mock private SchemaParserRegistry parserRegistry;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuditLogService auditLogService;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final ApiSchemaCatalogCodec codec = new ApiSchemaCatalogCodec(objectMapper);
    private final OperationCatalogDiff catalogDiff = new OperationCatalogDiff(objectMapper);
    private DefaultApiSchemaRevisionService service;

    private final UUID orgId = UUID.randomUUID();
    private final UUID connectorId = UUID.randomUUID();
    private final UUID schemaId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();

    private final ApiOperation listPets = new ApiOperation("listPets", "GET", "/pets", null, false, null, null);
    private final ApiOperation createPet = new ApiOperation("createPet", "POST", "/pets", null, true, null, null);
    private final ApiOperation deletePet = new ApiOperation("deletePet", "DELETE", "/pets/{id}", null, true, null,
            null);
    private final ApiOperation getPet = new ApiOperation("getPet", "GET", "/pets/{id}", null, false, null, null);

    @BeforeEach
    void setUp() {
        service = new DefaultApiSchemaRevisionService(connectorRepository, schemaRepository, revisionRepository,
                findingRepository, userPermissionRepository, groupPermissionRepository, sourceFetcher,
                parserRegistry, new OperationFilterMatcher(), catalogDiff, codec, objectMapper, eventPublisher,
                auditLogService, Clock.fixed(NOW, ZoneOffset.UTC), transactionManager);
    }

    private void connectorExists() {
        var connector = new ApiConnectorEntity();
        connector.setId(connectorId);
        connector.setOrganizationId(orgId);
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.of(connector));
    }

    private void connectorMissing() {
        when(connectorRepository.findByIdAndOrganizationId(connectorId, orgId)).thenReturn(Optional.empty());
    }

    private ApiSchemaEntity schema(String sourceUrl, List<ApiOperation> current) {
        var schema = new ApiSchemaEntity();
        schema.setId(schemaId);
        schema.setConnectorId(connectorId);
        schema.setSchemaType(ApiSchemaType.OPENAPI);
        schema.setSourceUrl(sourceUrl);
        schema.setParsedOperations(codec.writeOperations(current));
        schema.setOperationCount(current.size());
        schema.setRawContent("old-doc");
        lenient().when(schemaRepository.findByIdAndConnectorId(schemaId, connectorId)).thenReturn(Optional.of(schema));
        lenient().when(schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId))
                .thenReturn(Optional.of(schema));
        return schema;
    }

    private void upstreamServes(List<ApiOperation> operations) {
        when(sourceFetcher.fetch(eq(URL), theConnector())).thenReturn("new-doc");
        when(parserRegistry.parse(ApiSchemaType.OPENAPI, "new-doc")).thenReturn(new ParsedApiSchema(operations));
    }

    private List<ApiSchemaDriftFindingEntity> savedFindings() {
        var captor = ArgumentCaptor.forClass(ApiSchemaDriftFindingEntity.class);
        verify(findingRepository, org.mockito.Mockito.atLeast(0)).save(captor.capture());
        return captor.getAllValues();
    }

    // ---- refresh ----

    @Test
    void firstRefreshWithNoRevisionDiffsAgainstTheCurrentCatalog() {
        connectorExists();
        var schema = schema(URL, List.of(listPets, createPet));
        upstreamServes(List.of(listPets));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isFalse();
        assertThat(result.revisionId()).isNotNull();
        assertThat(result.findingCount()).isEqualTo(1);
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getOperationId)
                .containsExactly(tuple(ApiSchemaDriftKind.OPERATION_REMOVED, "createPet"));
        // The governed catalog itself is untouched by a refresh.
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, createPet);
        verify(schemaRepository).updateRefreshOutcome(schemaId, NOW, null);
    }

    @Test
    void aRevisionWithAnOpenFindingBumpsLastSeenAtOnly() {
        // A steady drifted upstream: its findings are still on screen, so it is not reported again.
        connectorExists();
        schema(URL, List.of(listPets));
        upstreamServes(List.of(listPets, createPet));
        var existing = revision(List.of(listPets, createPet));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, existing.getContentHash()))
                .thenReturn(Optional.of(existing));
        when(findingRepository.existsByRevisionIdAndStatus(existing.getId(), ApiSchemaDriftStatus.OPEN))
                .thenReturn(true);

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        assertThat(result.revisionId()).isNull();
        assertThat(existing.getLastSeenAt()).isEqualTo(NOW);
        verify(schemaRepository).updateRefreshOutcome(schemaId, NOW, null);
        verify(revisionRepository, never()).save(any());
        verify(findingRepository, never()).save(any());
        verify(findingRepository, never()).findByRevisionIdAndStatusAndResolvedByIsNotNull(any(), any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aRevisionWhoseFindingsTheSystemClosedIsReportedAgain() {
        // governed → drifted → governed (its findings closed with no resolved_by) → drifted again, with no
        // accept in between: nothing is on screen, so the drift is reported afresh.
        connectorExists();
        schema(URL, List.of(listPets, createPet));
        var drifted = revision(List.of(listPets, deletePet));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, drifted.getContentHash()))
                .thenReturn(Optional.of(drifted));
        when(findingRepository.findByRevisionIdAndStatusAndResolvedByIsNotNull(drifted.getId(),
                ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of());
        upstreamServes(List.of(listPets, deletePet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isFalse();
        assertThat(result.revisionId()).isEqualTo(drifted.getId());
        assertThat(result.findingCount()).isEqualTo(2);
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getOperationId, ApiSchemaDriftFindingEntity::getStatus)
                .containsExactly(
                        tuple(ApiSchemaDriftKind.OPERATION_REMOVED, "createPet", ApiSchemaDriftStatus.OPEN),
                        tuple(ApiSchemaDriftKind.OPERATION_ADDED, "deletePet", ApiSchemaDriftStatus.OPEN));
        verify(revisionRepository, never()).save(any());
        verify(revisionRepository, never()).findById(any());
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                drifted.getId(), 2, false));
    }

    @Test
    void anAdminDismissalSinceTheLastAcceptIsNotRaisedAgain() {
        connectorExists();
        var schema = schema(URL, List.of(listPets, createPet));
        var currentRevision = revision(List.of(listPets, createPet));
        currentRevision.setAcceptedAt(NOW.minusSeconds(60));
        schema.setCurrentRevisionId(currentRevision.getId());
        when(revisionRepository.findById(currentRevision.getId())).thenReturn(Optional.of(currentRevision));
        var drifted = revision(List.of(listPets, deletePet));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, drifted.getContentHash()))
                .thenReturn(Optional.of(drifted));
        // Dismissed at the accept boundary: sticky. Dismissed before the accept: about another catalog.
        var sticky = adminDismissed(drifted, ApiSchemaDriftKind.OPERATION_REMOVED, "createPet", NOW.minusSeconds(60));
        var stale = adminDismissed(drifted, ApiSchemaDriftKind.OPERATION_ADDED, "deletePet", NOW.minusSeconds(61));
        when(findingRepository.findByRevisionIdAndStatusAndResolvedByIsNotNull(drifted.getId(),
                ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of(sticky, stale));
        upstreamServes(List.of(listPets, deletePet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.findingCount()).isEqualTo(1);
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getOperationId)
                .containsExactly(tuple(ApiSchemaDriftKind.OPERATION_ADDED, "deletePet"));
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                drifted.getId(), 1, false));
    }

    @Test
    void aRevisionWhoseFindingsAnAdminAllDismissedStaysUnchanged() {
        connectorExists();
        schema(URL, List.of(listPets, createPet));
        var drifted = revision(List.of(listPets));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, drifted.getContentHash()))
                .thenReturn(Optional.of(drifted));
        // Nothing accepted yet: every admin dismissal of the revision counts, however old.
        when(findingRepository.findByRevisionIdAndStatusAndResolvedByIsNotNull(drifted.getId(),
                ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of(
                        adminDismissed(drifted, ApiSchemaDriftKind.OPERATION_REMOVED, "createPet",
                                NOW.minusSeconds(86_400))));
        upstreamServes(List.of(listPets));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        assertThat(drifted.getLastSeenAt()).isEqualTo(NOW);
        verify(findingRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aRevisionSeenBeforeTheLastAcceptIsReportedAgainAfterARollback() {
        // v1 → v2 (accepted) → v1 (accepted) → v2 again: the v2 revision row exists and was accepted
        // once, but nothing has been reported against the current v1 catalog.
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        var currentRevision = revision(List.of(listPets));
        currentRevision.setAcceptedAt(NOW.minusSeconds(60));
        schema.setCurrentRevisionId(currentRevision.getId());
        when(revisionRepository.findById(currentRevision.getId())).thenReturn(Optional.of(currentRevision));
        var v2 = revision(List.of(listPets, createPet));
        v2.setAcceptedAt(NOW.minusSeconds(600));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, v2.getContentHash())).thenReturn(Optional.of(v2));
        upstreamServes(List.of(listPets, createPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isFalse();
        assertThat(result.revisionId()).isEqualTo(v2.getId());
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getRevisionId)
                .containsExactly(tuple(ApiSchemaDriftKind.OPERATION_ADDED, v2.getId()));
        verify(revisionRepository, never()).save(any());
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                v2.getId(), 1, false));
    }

    @Test
    void aReusedRevisionWithNoVisibleDifferenceIsUnchanged() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        schema.setOperationFilter(codec.writeFilter(
                new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false)));
        var hidden = List.of(listPets, new ApiOperation("purge", "POST", "/internal/purge", null, true, null, null));
        var existing = revision(hidden);
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, existing.getContentHash()))
                .thenReturn(Optional.of(existing));
        upstreamServes(hidden);

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        verify(findingRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void returningToTheGovernedCatalogResolvesOpenFindings() {
        connectorExists();
        schema(URL, List.of(listPets));
        upstreamServes(List.of(listPets));
        var stale = finding(ApiSchemaDriftStatus.OPEN);
        when(findingRepository.findBySchemaIdAndStatus(schemaId, ApiSchemaDriftStatus.OPEN)).thenReturn(List.of(stale));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        assertThat(stale.getStatus()).isEqualTo(ApiSchemaDriftStatus.DISMISSED);
        assertThat(stale.getResolvedAt()).isEqualTo(NOW);
        assertThat(stale.getResolvedBy()).isNull();
    }

    @Test
    void aConcurrentRefreshThatStoredTheRevisionFirstIsUnchanged() {
        connectorExists();
        schema(URL, List.of(listPets));
        upstreamServes(List.of(createPet));
        when(revisionRepository.save(any())).thenThrow(new DataIntegrityViolationException("uq_api_schema_revisions_hash"));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aCatalogEqualToTheCurrentOneIsUnchangedEvenWithoutARevision() {
        connectorExists();
        schema(URL, List.of(listPets, createPet));
        upstreamServes(List.of(createPet, listPets));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        verify(revisionRepository, never()).save(any());
        verify(findingRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void aChangedCatalogInsertsOneRevisionWithTheExactFindingsAndPublishesOnce() {
        connectorExists();
        schema(URL, List.of(listPets, createPet));
        var listPetsNowWrites = new ApiOperation("listPets", "GET", "/pets", null, true, null, null);
        upstreamServes(List.of(listPetsNowWrites, deletePet));

        var result = service.refresh(connectorId, orgId, schemaId);

        var revisionCaptor = ArgumentCaptor.forClass(ApiSchemaRevisionEntity.class);
        verify(revisionRepository).save(revisionCaptor.capture());
        var revision = revisionCaptor.getValue();
        assertThat(revision.getId()).isEqualTo(result.revisionId());
        assertThat(revision.getContentHash()).isEqualTo(catalogDiff.contentHash(List.of(listPetsNowWrites, deletePet)));
        assertThat(revision.getOperationCount()).isEqualTo(2);
        assertThat(revision.getRawContent()).isEqualTo("new-doc");
        assertThat(revision.getFetchedAt()).isEqualTo(NOW);
        assertThat(revision.getLastSeenAt()).isEqualTo(NOW);
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getOperationId)
                .containsExactly(
                        tuple(ApiSchemaDriftKind.OPERATION_REMOVED, "createPet"),
                        tuple(ApiSchemaDriftKind.OPERATION_ADDED, "deletePet"),
                        tuple(ApiSchemaDriftKind.CLASSIFICATION_FLIPPED, "listPets"));
        assertThat(savedFindings()).allSatisfy(f -> {
            assertThat(f.getStatus()).isEqualTo(ApiSchemaDriftStatus.OPEN);
            assertThat(f.getOrganizationId()).isEqualTo(orgId);
            assertThat(f.getRevisionId()).isEqualTo(revision.getId());
        });
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                revision.getId(), 3, false));
    }

    @Test
    void findingsAreComputedAfterTheFilterOnBothSides() {
        connectorExists();
        var schema = schema(URL, List.of(listPets, new ApiOperation("sync", "POST", "/internal/sync", null, true,
                null, null)));
        schema.setOperationFilter(codec.writeFilter(
                new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false)));
        upstreamServes(List.of(listPets, new ApiOperation("purge", "POST", "/internal/purge", null, true, null,
                null)));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isFalse();
        assertThat(result.findingCount()).isZero();
        verify(revisionRepository).save(any());
        verify(findingRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void theParserSanitizedContentIsWhatTheRevisionStores() {
        connectorExists();
        schema(URL, List.of(listPets));
        when(sourceFetcher.fetch(eq(URL), theConnector())).thenReturn("{\"token\":\"SECRET\"}");
        when(parserRegistry.parse(ApiSchemaType.OPENAPI, "{\"token\":\"SECRET\"}"))
                .thenReturn(new ParsedApiSchema(List.of(createPet), null, "{\"redacted\":true}"));

        service.refresh(connectorId, orgId, schemaId);

        var captor = ArgumentCaptor.forClass(ApiSchemaRevisionEntity.class);
        verify(revisionRepository).save(captor.capture());
        assertThat(captor.getValue().getRawContent()).isEqualTo("{\"redacted\":true}");
    }

    @Test
    void aRemovedOperationRecordsEveryGrantThatNamesIt() {
        connectorExists();
        schema(URL, List.of(listPets, createPet));
        upstreamServes(List.of(listPets));
        var user1 = UUID.randomUUID();
        var user2 = UUID.randomUUID();
        var group1 = UUID.randomUUID();
        when(userPermissionRepository.findIdsByConnectorIdAndAllowedOperation(connectorId, "createPet"))
                .thenReturn(List.of(user1, user2));
        when(groupPermissionRepository.findIdsByConnectorIdAndAllowedOperation(connectorId, "createPet"))
                .thenReturn(List.of(group1));

        service.refresh(connectorId, orgId, schemaId);

        var finding = savedFindings().getFirst();
        assertThat(finding.getAffectedGrantCount()).isEqualTo(3);
        // Round-trips into the read view.
        when(findingRepository.findByConnectorIdOrderByCreatedAtDesc(connectorId)).thenReturn(List.of(finding));
        var view = service.listFindings(connectorId, orgId, null).getFirst();
        assertThat(view.affectedGrantCount()).isEqualTo(3);
        assertThat(view.affectedUserGrantIds()).containsExactly(user1, user2);
        assertThat(view.affectedGroupGrantIds()).containsExactly(group1);
        assertThat(view.before()).isEqualTo(createPet);
        assertThat(view.after()).isNull();
    }

    @Test
    void aFetchFailureRecordsTheErrorAndProducesNothing() {
        connectorExists();
        schema(URL, List.of(listPets));
        when(sourceFetcher.fetch(eq(URL), theConnector())).thenThrow(new ApiSchemaFetchException("Schema URL returned HTTP 502"));

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaFetchException.class);

        verify(schemaRepository).updateRefreshOutcome(schemaId, NOW, "Schema URL returned HTTP 502");
        verify(revisionRepository, never()).save(any());
        verifyNoInteractions(findingRepository, eventPublisher, parserRegistry);
    }

    @Test
    void aParseFailureRecordsATruncatedErrorAndProducesNothing() {
        connectorExists();
        schema(URL, List.of(listPets));
        when(sourceFetcher.fetch(eq(URL), theConnector())).thenReturn("garbage");
        when(parserRegistry.parse(ApiSchemaType.OPENAPI, "garbage"))
                .thenThrow(new ApiSchemaParseException("x".repeat(5000)));

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaParseException.class);

        verify(schemaRepository).updateRefreshOutcome(schemaId, NOW,
                "x".repeat(DefaultApiSchemaRevisionService.MAX_ERROR_LENGTH));
        verify(revisionRepository, never()).save(any());
        verifyNoInteractions(findingRepository, eventPublisher);
    }

    @Test
    void aFailureWithoutAMessageStillRecordsAnError() {
        connectorExists();
        schema(URL, List.of(listPets));
        when(sourceFetcher.fetch(eq(URL), theConnector())).thenThrow(new ApiSchemaFetchException(null));

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaFetchException.class);

        verify(schemaRepository).updateRefreshOutcome(schemaId, NOW, "Schema refresh failed");
    }

    @Test
    void refreshRejectsASchemaWithoutSourceUrl() {
        connectorExists();
        schema(null, List.of(listPets));

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaNotRefreshableException.class);
        verifyNoInteractions(sourceFetcher);
    }

    @Test
    void refreshRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verifyNoInteractions(sourceFetcher);
    }

    @Test
    void refreshRejectsAnUnknownSchema() {
        connectorExists();

        assertThatThrownBy(() -> service.refresh(connectorId, orgId, schemaId))
                .isInstanceOf(ApiSchemaNotFoundException.class);
    }

    // ---- auto-accept of additions (#1329) ----

    private ApiSchemaEntity autoAcceptingSchema(List<ApiOperation> current) {
        var schema = schema(URL, current);
        schema.setAutoAcceptAdditions(true);
        lenient().when(schemaRepository.save(schema)).thenReturn(schema);
        lenient().when(revisionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        return schema;
    }

    @Test
    void anAdditionsOnlyRevisionIsAutoAcceptedWithNoActor() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        // An older revision's drift an admin never looked at: the upstream has moved past it.
        var olderOpen = finding(ApiSchemaDriftStatus.OPEN);
        var thisRevisionsFinding = new ArrayList<ApiSchemaDriftFindingEntity>();
        when(findingRepository.save(any(ApiSchemaDriftFindingEntity.class))).thenAnswer(invocation -> {
            thisRevisionsFinding.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(findingRepository.findBySchemaIdAndStatus(schemaId, ApiSchemaDriftStatus.OPEN))
                .thenAnswer(invocation -> {
                    var open = new ArrayList<>(thisRevisionsFinding);
                    open.add(olderOpen);
                    return open;
                });
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isTrue();
        assertThat(result.findingCount()).isEqualTo(1);
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, getPet);
        assertThat(schema.getCurrentRevisionId()).isEqualTo(result.revisionId());
        assertThat(schema.getOperationCount()).isEqualTo(2);
        assertThat(schema.getRawContent()).isEqualTo("new-doc");
        // The managed row is saved whole: the refresh stamp must survive it.
        assertThat(schema.getLastRefreshAt()).isEqualTo(NOW);
        assertThat(schema.getLastRefreshError()).isNull();
        assertThat(thisRevisionsFinding).singleElement().satisfies(f -> {
            assertThat(f.getStatus()).isEqualTo(ApiSchemaDriftStatus.ACCEPTED);
            assertThat(f.getResolvedBy()).isNull();
            assertThat(f.getResolvedAt()).isEqualTo(NOW);
        });
        // Never "accepted" with no human: closed as a system dismissal.
        assertThat(olderOpen.getStatus()).isEqualTo(ApiSchemaDriftStatus.DISMISSED);
        assertThat(olderOpen.getResolvedBy()).isNull();
        assertThat(olderOpen.getResolvedAt()).isEqualTo(NOW);
        var revisionCaptor = ArgumentCaptor.forClass(ApiSchemaRevisionEntity.class);
        verify(revisionRepository, org.mockito.Mockito.atLeastOnce()).save(revisionCaptor.capture());
        var accepted = revisionCaptor.getValue();
        assertThat(accepted.getAcceptedAt()).isEqualTo(NOW);
        assertThat(accepted.getAcceptedBy()).isNull();

        var audit = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditLogService).record(audit.capture());
        assertThat(audit.getValue().action()).isEqualTo(AuditAction.API_SCHEMA_REVISION_ACCEPTED);
        assertThat(audit.getValue().actorId()).isNull();
        assertThat(audit.getValue().resourceId()).isEqualTo(connectorId);
        assertThat(audit.getValue().organizationId()).isEqualTo(orgId);
        assertThat(audit.getValue().metadata())
                .containsEntry("trigger", "auto_accept")
                .containsEntry("revision_id", result.revisionId().toString())
                .containsEntry("added_operation_ids", List.of("getPet"))
                .containsEntry("operation_count", 2);
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                result.revisionId(), 1, true));
    }

    @Test
    void anAddedWriteOperationLeavesTheRevisionForAnAdmin() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        upstreamServes(List.of(listPets, getPet, createPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(result.findingCount()).isEqualTo(2);
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets);
        assertThat(schema.getCurrentRevisionId()).isNull();
        verifyNoInteractions(auditLogService);
        verify(schemaRepository, never()).save(any());
        verify(eventPublisher).publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, orgId,
                result.revisionId(), 2, false));
    }

    @Test
    void aRemovalOutsideTheImportFilterBlocksAutoAccept() {
        // The filtered findings are one addition, but accept rewrites the full catalog: the hidden removal
        // must not go live unreviewed.
        connectorExists();
        var internalOp = new ApiOperation("internalPing", "GET", "/internal/ping", null, false, null, null);
        var schema = autoAcceptingSchema(List.of(listPets, internalOp));
        schema.setOperationFilter(codec.writeFilter(
                new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false)));
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(savedFindings()).extracting(ApiSchemaDriftFindingEntity::getKind,
                        ApiSchemaDriftFindingEntity::getOperationId)
                .containsExactly(tuple(ApiSchemaDriftKind.OPERATION_ADDED, "getPet"));
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, internalOp);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void additionsHiddenByTheFilterAreAcceptedWithoutANotification() {
        connectorExists();
        var internalOp = new ApiOperation("internalPing", "GET", "/internal/ping", null, false, null, null);
        var schema = autoAcceptingSchema(List.of(listPets));
        schema.setOperationFilter(codec.writeFilter(
                new OperationFilter(null, List.of("/internal/**"), null, null, null, null, null, null, false)));
        upstreamServes(List.of(listPets, internalOp));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isTrue();
        assertThat(result.findingCount()).isZero();
        assertThat(result.unchanged()).isFalse();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, internalOp);
        // The filter still hides it from the governed catalog.
        assertThat(schema.getOperationCount()).isEqualTo(1);
        verify(auditLogService).record(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void theToggleOffNeverAutoAccepts() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void anAdminDismissalOfTheRevisionIsNeverOverriddenByAutoAccept() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        var drifted = revision(List.of(listPets, getPet));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, drifted.getContentHash()))
                .thenReturn(Optional.of(drifted));
        var dismissed = adminDismissed(drifted, ApiSchemaDriftKind.OPERATION_ADDED, "getPet", NOW.minusSeconds(5));
        when(findingRepository.findByRevisionIdAndStatusAndResolvedByIsNotNull(drifted.getId(),
                ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of(dismissed));
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.unchanged()).isTrue();
        assertThat(result.autoAccepted()).isFalse();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void aStoredRevisionWithNoOpenFindingIsAutoAcceptedOnTheNextRefresh() {
        // The toggle was turned on after the drift was reported and its findings closed by the system.
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        var drifted = revision(List.of(listPets, getPet));
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, drifted.getContentHash()))
                .thenReturn(Optional.of(drifted));
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isTrue();
        assertThat(result.revisionId()).isEqualTo(drifted.getId());
        assertThat(schema.getCurrentRevisionId()).isEqualTo(drifted.getId());
        assertThat(drifted.getAcceptedAt()).isEqualTo(NOW);
    }

    @Test
    void anAuditFailureNeverFailsTheAutoAccept() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        doThrow(new IllegalStateException("audit down")).when(auditLogService).record(any());
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isTrue();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, getPet);
    }

    @Test
    void aTagChangeTheDiffDoesNotReportStillBlocksAutoAccept() {
        // The import filter hides a write by its tag; the upstream drops the tag and adds a read. The diff
        // reports only the addition, but accepting would put the write into the governed catalog.
        connectorExists();
        var deleteUser = new ApiOperation("deleteUser", "DELETE", "/users/{id}", null, true, null, null,
                List.of("admin"), null);
        var schema = autoAcceptingSchema(List.of(listPets, deleteUser));
        schema.setOperationFilter(codec.writeFilter(
                new OperationFilter(null, null, null, null, null, null, null, List.of("admin"), false)));
        var untagged = new ApiOperation("deleteUser", "DELETE", "/users/{id}", null, true, null, null,
                List.of(), null);
        upstreamServes(List.of(listPets, untagged, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets, deleteUser);
        verifyNoInteractions(auditLogService);
    }

    @Test
    void addedReadOperationIdsNeedsEveryCurrentOperationUnchanged() {
        var deprecatedPets = new ApiOperation("listPets", "GET", "/pets", null, false, null, null, null, true);
        assertThat(DefaultApiSchemaRevisionService.addedReadOperationIds(List.of(deprecatedPets),
                List.of(listPets, getPet))).isEmpty();
        assertThat(DefaultApiSchemaRevisionService.addedReadOperationIds(List.of(listPets),
                List.of(listPets, getPet, createPet))).isEmpty();
        assertThat(DefaultApiSchemaRevisionService.addedReadOperationIds(List.of(listPets), List.of(listPets)))
                .isEmpty();
        assertThat(DefaultApiSchemaRevisionService.addedReadOperationIds(List.of(listPets, getPet),
                List.of(getPet))).isEmpty();
        assertThat(DefaultApiSchemaRevisionService.addedReadOperationIds(List.of(listPets),
                List.of(getPet, listPets))).containsExactly("getPet");
    }

    @Test
    void aRevisionAnAdminRolledBackFromIsNeverAutoAcceptedAgain() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        var supersededByRollback = revision(List.of(listPets, getPet));
        supersededByRollback.setAcceptedAt(NOW.minusSeconds(3600));
        supersededByRollback.setAcceptedBy(adminId);
        when(revisionRepository.findBySchemaIdAndContentHash(schemaId, supersededByRollback.getContentHash()))
                .thenReturn(Optional.of(supersededByRollback));
        upstreamServes(List.of(listPets, getPet));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(supersededByRollback.getAcceptedBy()).isEqualTo(adminId);
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets);
    }

    @Test
    void aDismissalOnAnotherRevisionStillBlocksTheSameAddition() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        var dismissedElsewhere = finding(ApiSchemaDriftStatus.DISMISSED);
        dismissedElsewhere.setOperationId("getPet");
        dismissedElsewhere.setResolvedBy(adminId);
        dismissedElsewhere.setCreatedAt(NOW.minusSeconds(30));
        when(findingRepository.findBySchemaIdAndKindAndStatusAndResolvedByIsNotNull(schemaId,
                ApiSchemaDriftKind.OPERATION_ADDED, ApiSchemaDriftStatus.DISMISSED))
                .thenReturn(List.of(dismissedElsewhere));
        upstreamServes(List.of(listPets, getPet, deletePetRead()));

        var result = service.refresh(connectorId, orgId, schemaId);

        assertThat(result.autoAccepted()).isFalse();
        assertThat(codec.readOperations(schema.getParsedOperations())).containsExactly(listPets);
    }

    @Test
    void aDismissalBeforeTheLastAcceptNoLongerBlocks() {
        connectorExists();
        var schema = autoAcceptingSchema(List.of(listPets));
        var currentRevision = revision(List.of(listPets));
        currentRevision.setAcceptedAt(NOW.minusSeconds(60));
        schema.setCurrentRevisionId(currentRevision.getId());
        when(revisionRepository.findById(currentRevision.getId())).thenReturn(Optional.of(currentRevision));
        var stale = finding(ApiSchemaDriftStatus.DISMISSED);
        stale.setOperationId("getPet");
        stale.setResolvedBy(adminId);
        stale.setCreatedAt(NOW.minusSeconds(61));
        when(findingRepository.findBySchemaIdAndKindAndStatusAndResolvedByIsNotNull(schemaId,
                ApiSchemaDriftKind.OPERATION_ADDED, ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of(stale));
        upstreamServes(List.of(listPets, getPet));

        assertThat(service.refresh(connectorId, orgId, schemaId).autoAccepted()).isTrue();
    }

    @Test
    void theAutoAcceptAuditIsWrittenOnlyAfterCommit() {
        connectorExists();
        autoAcceptingSchema(List.of(listPets));
        upstreamServes(List.of(listPets, getPet));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.refresh(connectorId, orgId, schemaId);

            verifyNoInteractions(auditLogService);
            var synchronizations =
                    org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            synchronizations.getFirst().afterCommit();
            verify(auditLogService).record(any());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static ApiOperation deletePetRead() {
        return new ApiOperation("findPetsByTag", "GET", "/pets/by-tag", null, false, null, null);
    }

    @Test
    void updateRefreshPolicySetsTheAutoAcceptToggle() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        when(schemaRepository.save(schema)).thenReturn(schema);

        assertThat(service.updateRefreshPolicy(connectorId, orgId, schemaId, null, true).autoAcceptAdditions())
                .isTrue();
        assertThat(service.updateRefreshPolicy(connectorId, orgId, schemaId, 30, false).autoAcceptAdditions())
                .isFalse();
    }

    // ---- refresh policy ----

    @Test
    void updateRefreshPolicySetsAndClearsTheInterval() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        when(schemaRepository.save(schema)).thenReturn(schema);

        assertThat(service.updateRefreshPolicy(connectorId, orgId, schemaId, 30, false).refreshIntervalMinutes())
                .isEqualTo(30);
        assertThat(service.updateRefreshPolicy(connectorId, orgId, schemaId, null, false).refreshIntervalMinutes())
                .isNull();
    }

    @Test
    void updateRefreshPolicyRejectsASchemaWithoutSourceUrl() {
        connectorExists();
        schema(" ", List.of(listPets));

        assertThatThrownBy(() -> service.updateRefreshPolicy(connectorId, orgId, schemaId, 30, false))
                .isInstanceOf(ApiSchemaNotRefreshableException.class);
    }

    @Test
    void updateRefreshPolicyRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.updateRefreshPolicy(connectorId, orgId, schemaId, 30, false))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    // ---- listings ----

    @Test
    void listRevisionsMapsNewestFirst() {
        connectorExists();
        schema(URL, List.of(listPets));
        var revision = revision(List.of(listPets));
        when(revisionRepository.findBySchemaIdOrderByFetchedAtDesc(schemaId)).thenReturn(List.of(revision));

        var listed = service.listRevisions(connectorId, orgId, schemaId);

        assertThat(listed).singleElement().satisfies(v -> {
            assertThat(v.id()).isEqualTo(revision.getId());
            assertThat(v.contentHash()).isEqualTo(revision.getContentHash());
            assertThat(v.operationCount()).isEqualTo(1);
        });
    }

    @Test
    void listRevisionsRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.listRevisions(connectorId, orgId, schemaId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    @Test
    void listFindingsFiltersByStatus() {
        connectorExists();
        var finding = finding(ApiSchemaDriftStatus.DISMISSED);
        finding.setDetail("{\"before\":null,\"after\":{\"operationId\":\"x\",\"verb\":\"GET\",\"path\":\"/x\","
                + "\"write\":false}}");
        when(findingRepository.findByConnectorIdAndStatusOrderByCreatedAtDesc(connectorId,
                ApiSchemaDriftStatus.DISMISSED)).thenReturn(List.of(finding));

        var listed = service.listFindings(connectorId, orgId, ApiSchemaDriftStatus.DISMISSED);

        assertThat(listed).singleElement().satisfies(v -> {
            assertThat(v.status()).isEqualTo(ApiSchemaDriftStatus.DISMISSED);
            assertThat(v.before()).isNull();
            assertThat(v.after().operationId()).isEqualTo("x");
            assertThat(v.affectedUserGrantIds()).isEmpty();
        });
    }

    @Test
    void listFindingsRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.listFindings(connectorId, orgId, null))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    // ---- accept ----

    @Test
    void acceptRewritesTheSchemaInPlaceKeepsTheFilterAndAcceptsOpenFindings() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        var filterJson = codec.writeFilter(
                new OperationFilter(null, null, null, List.of("DELETE"), null, null, null, null, false));
        schema.setOperationFilter(filterJson);
        var revision = revision(List.of(listPets, createPet, deletePet));
        revision.setRawContent("new-doc");
        when(revisionRepository.findByIdAndSchemaId(revision.getId(), schemaId)).thenReturn(Optional.of(revision));
        var open = new ArrayList<ApiSchemaDriftFindingEntity>();
        open.add(finding(ApiSchemaDriftStatus.OPEN));
        open.add(finding(ApiSchemaDriftStatus.OPEN));
        when(findingRepository.findBySchemaIdAndStatus(schemaId, ApiSchemaDriftStatus.OPEN)).thenReturn(open);
        when(schemaRepository.save(schema)).thenReturn(schema);
        when(revisionRepository.save(revision)).thenReturn(revision);

        var accepted = service.accept(connectorId, orgId, schemaId, revision.getId(), adminId);

        assertThat(schema.getId()).isEqualTo(schemaId);
        assertThat(schema.getParsedOperations()).isEqualTo(revision.getParsedOperations());
        assertThat(schema.getRawContent()).isEqualTo("new-doc");
        assertThat(schema.getOperationFilter()).isEqualTo(filterJson);
        assertThat(schema.getOperationCount()).isEqualTo(2); // DELETE excluded by the kept filter
        assertThat(schema.getCurrentRevisionId()).isEqualTo(revision.getId());
        assertThat(revision.getAcceptedAt()).isEqualTo(NOW);
        assertThat(revision.getAcceptedBy()).isEqualTo(adminId);
        assertThat(open).allSatisfy(f -> {
            assertThat(f.getStatus()).isEqualTo(ApiSchemaDriftStatus.ACCEPTED);
            assertThat(f.getResolvedAt()).isEqualTo(NOW);
            assertThat(f.getResolvedBy()).isEqualTo(adminId);
        });
        assertThat(accepted.schema().currentRevisionId()).isEqualTo(revision.getId());
        assertThat(accepted.schema().totalOperationCount()).isEqualTo(3);
        assertThat(accepted.revision().contentHash()).isEqualTo(revision.getContentHash());
    }

    @Test
    void anEarlierAcceptedRevisionCanBeAcceptedAgain() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        schema.setCurrentRevisionId(UUID.randomUUID());
        var revision = revision(List.of(createPet));
        revision.setAcceptedAt(NOW.minusSeconds(3600));
        when(revisionRepository.findByIdAndSchemaId(revision.getId(), schemaId)).thenReturn(Optional.of(revision));
        when(schemaRepository.save(schema)).thenReturn(schema);
        when(revisionRepository.save(revision)).thenReturn(revision);

        service.accept(connectorId, orgId, schemaId, revision.getId(), adminId);

        assertThat(schema.getCurrentRevisionId()).isEqualTo(revision.getId());
        assertThat(revision.getAcceptedAt()).isEqualTo(NOW);
    }

    @Test
    void acceptingTheGovernedRevisionIsAConflict() {
        connectorExists();
        var schema = schema(URL, List.of(listPets));
        var revision = revision(List.of(createPet));
        revision.setAcceptedAt(NOW.minusSeconds(60));
        schema.setCurrentRevisionId(revision.getId());
        when(revisionRepository.findByIdAndSchemaId(revision.getId(), schemaId)).thenReturn(Optional.of(revision));

        assertThatThrownBy(() -> service.accept(connectorId, orgId, schemaId, revision.getId(), adminId))
                .isInstanceOf(ApiSchemaRevisionAlreadyAcceptedException.class);
        verify(schemaRepository, never()).save(any());
    }

    @Test
    void acceptRejectsARevisionOfAnotherSchema() {
        connectorExists();
        schema(URL, List.of(listPets));
        var revisionId = UUID.randomUUID();

        assertThatThrownBy(() -> service.accept(connectorId, orgId, schemaId, revisionId, adminId))
                .isInstanceOf(ApiSchemaRevisionNotFoundException.class);
    }

    @Test
    void acceptRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.accept(connectorId, orgId, schemaId, UUID.randomUUID(), adminId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
    }

    // ---- dismiss ----

    @Test
    void dismissMarksAnOpenFindingDismissed() {
        connectorExists();
        var finding = finding(ApiSchemaDriftStatus.OPEN);
        when(findingRepository.findByIdAndConnectorId(finding.getId(), connectorId)).thenReturn(Optional.of(finding));

        assertThat(service.dismissFinding(connectorId, orgId, finding.getId(), adminId)).isTrue();

        assertThat(finding.getStatus()).isEqualTo(ApiSchemaDriftStatus.DISMISSED);
        assertThat(finding.getResolvedBy()).isEqualTo(adminId);
        assertThat(finding.getResolvedAt()).isEqualTo(NOW);
        verify(findingRepository).save(finding);
    }

    @Test
    void dismissLeavesAFindingThatIsNoLongerOpen() {
        connectorExists();
        var finding = finding(ApiSchemaDriftStatus.ACCEPTED);
        when(findingRepository.findByIdAndConnectorId(finding.getId(), connectorId)).thenReturn(Optional.of(finding));

        assertThat(service.dismissFinding(connectorId, orgId, finding.getId(), adminId)).isFalse();

        assertThat(finding.getStatus()).isEqualTo(ApiSchemaDriftStatus.ACCEPTED);
        verify(findingRepository, never()).save(any());
    }

    @Test
    void dismissRejectsAnUnknownFinding() {
        connectorExists();
        var findingId = UUID.randomUUID();
        when(findingRepository.findByIdAndConnectorId(eq(findingId), eq(connectorId))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.dismissFinding(connectorId, orgId, findingId, adminId))
                .isInstanceOf(ApiSchemaDriftFindingNotFoundException.class);
    }

    @Test
    void dismissRejectsAConnectorOutsideTheOrganization() {
        connectorMissing();

        assertThatThrownBy(() -> service.dismissFinding(connectorId, orgId, UUID.randomUUID(), adminId))
                .isInstanceOf(ApiConnectorNotFoundException.class);
        verifyNoInteractions(findingRepository);
    }

    private ApiSchemaRevisionEntity revision(List<ApiOperation> operations) {
        var revision = new ApiSchemaRevisionEntity();
        revision.setId(UUID.randomUUID());
        revision.setSchemaId(schemaId);
        revision.setConnectorId(connectorId);
        revision.setContentHash(catalogDiff.contentHash(operations));
        revision.setParsedOperations(codec.writeOperations(operations));
        revision.setOperationCount(operations.size());
        revision.setFetchedAt(NOW.minusSeconds(600));
        revision.setLastSeenAt(NOW.minusSeconds(600));
        return revision;
    }

    private ApiSchemaDriftFindingEntity finding(ApiSchemaDriftStatus status) {
        var finding = new ApiSchemaDriftFindingEntity();
        finding.setId(UUID.randomUUID());
        finding.setOrganizationId(orgId);
        finding.setConnectorId(connectorId);
        finding.setSchemaId(schemaId);
        finding.setRevisionId(UUID.randomUUID());
        finding.setKind(ApiSchemaDriftKind.OPERATION_ADDED);
        finding.setOperationId("x");
        finding.setStatus(status);
        return finding;
    }

    private ApiSchemaDriftFindingEntity adminDismissed(ApiSchemaRevisionEntity revision, ApiSchemaDriftKind kind,
                                                       String operationId, Instant createdAt) {
        var finding = finding(ApiSchemaDriftStatus.DISMISSED);
        finding.setRevisionId(revision.getId());
        finding.setKind(kind);
        finding.setOperationId(operationId);
        finding.setCreatedAt(createdAt);
        finding.setResolvedAt(createdAt.plusSeconds(1));
        finding.setResolvedBy(adminId);
        return finding;
    }

    /** The fetch must receive the connector the service loaded, so its TLS context applies (#1406). */
    private ApiConnectorEntity theConnector() {
        return argThat(connector -> connector != null && connectorId.equals(connector.getId()));
    }
}
