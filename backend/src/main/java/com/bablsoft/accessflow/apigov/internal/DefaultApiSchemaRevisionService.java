package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.AcceptedApiSchemaRevision;
import com.bablsoft.accessflow.apigov.api.ApiConnectorNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiOperation;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftFindingNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftFindingView;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftKind;
import com.bablsoft.accessflow.apigov.api.ApiSchemaDriftStatus;
import com.bablsoft.accessflow.apigov.api.ApiSchemaFetchException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaNotRefreshableException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaParseException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRefreshResult;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionAlreadyAcceptedException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionService;
import com.bablsoft.accessflow.apigov.api.ApiSchemaRevisionView;
import com.bablsoft.accessflow.apigov.api.ApiSchemaType;
import com.bablsoft.accessflow.apigov.api.ApiSchemaView;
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
import com.bablsoft.accessflow.apigov.internal.schema.OperationDiffFinding;
import com.bablsoft.accessflow.apigov.internal.schema.OperationFilterMatcher;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaParserRegistry;
import com.bablsoft.accessflow.apigov.internal.schema.SchemaSourceFetcher;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Drift detection for {@code sourceUrl} schemas (#893). A refresh fetches and parses outside any
 * database transaction (the upstream may take its full 15 s timeout), then persists in a short one.
 * The governed catalog on {@code api_schemas} is only ever rewritten through {@link #accept}'s chokepoint —
 * by an admin, or by a refresh of a schema that opted into auto-accepting additions-only revisions (#1329).
 */
@Service
@Slf4j
public class DefaultApiSchemaRevisionService implements ApiSchemaRevisionService {

    static final int MAX_ERROR_LENGTH = 1024;

    private final ApiConnectorRepository connectorRepository;
    private final ApiSchemaRepository schemaRepository;
    private final ApiSchemaRevisionRepository revisionRepository;
    private final ApiSchemaDriftFindingRepository findingRepository;
    private final ApiConnectorUserPermissionRepository userPermissionRepository;
    private final ApiConnectorGroupPermissionRepository groupPermissionRepository;
    private final SchemaSourceFetcher sourceFetcher;
    private final SchemaParserRegistry parserRegistry;
    private final OperationFilterMatcher filterMatcher;
    private final OperationCatalogDiff catalogDiff;
    private final ApiSchemaCatalogCodec codec;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    @SuppressWarnings("java:S107") // Collaborators only; grouping them would just hide the dependencies.
    public DefaultApiSchemaRevisionService(ApiConnectorRepository connectorRepository,
                                           ApiSchemaRepository schemaRepository,
                                           ApiSchemaRevisionRepository revisionRepository,
                                           ApiSchemaDriftFindingRepository findingRepository,
                                           ApiConnectorUserPermissionRepository userPermissionRepository,
                                           ApiConnectorGroupPermissionRepository groupPermissionRepository,
                                           SchemaSourceFetcher sourceFetcher,
                                           SchemaParserRegistry parserRegistry,
                                           OperationFilterMatcher filterMatcher,
                                           OperationCatalogDiff catalogDiff,
                                           ApiSchemaCatalogCodec codec,
                                           ObjectMapper objectMapper,
                                           ApplicationEventPublisher eventPublisher,
                                           AuditLogService auditLogService,
                                           Clock clock,
                                           PlatformTransactionManager transactionManager) {
        this.connectorRepository = connectorRepository;
        this.schemaRepository = schemaRepository;
        this.revisionRepository = revisionRepository;
        this.findingRepository = findingRepository;
        this.userPermissionRepository = userPermissionRepository;
        this.groupPermissionRepository = groupPermissionRepository;
        this.sourceFetcher = sourceFetcher;
        this.parserRegistry = parserRegistry;
        this.filterMatcher = filterMatcher;
        this.catalogDiff = catalogDiff;
        this.codec = codec;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.auditLogService = auditLogService;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public ApiSchemaRefreshResult refresh(UUID connectorId, UUID organizationId, UUID schemaId) {
        var source = transactionTemplate.execute(status -> {
            var connector = connectorRepository.findByIdAndOrganizationId(connectorId, organizationId)
                    .orElseThrow(() -> new ApiConnectorNotFoundException(connectorId));
            var schema = requireSchema(connectorId, schemaId);
            if (isBlank(schema.getSourceUrl())) {
                throw new ApiSchemaNotRefreshableException(schemaId);
            }
            return new RefreshSource(schema.getSchemaType(), schema.getSourceUrl(), connector.getOrganizationId(),
                    connector);
        });
        String content;
        ParsedApiSchema parsed;
        try {
            content = sourceFetcher.fetch(source.sourceUrl(), source.connector());
            parsed = parserRegistry.parse(source.schemaType(), content);
        } catch (ApiSchemaFetchException | ApiSchemaParseException ex) {
            // Fail-safe: an unreachable or unparseable upstream is recorded, never reported as drift.
            recordFailure(schemaId, ex.getMessage());
            throw ex;
        }
        var stored = parsed.sanitizedContent() != null ? parsed.sanitizedContent() : content;
        try {
            return transactionTemplate.execute(status ->
                    persist(connectorId, source.organizationId(), schemaId, parsed.operations(), stored));
        } catch (DataIntegrityViolationException ex) {
            // A concurrent refresh of the same schema stored this revision first.
            log.info("Concurrent refresh of API schema {} already stored this revision", schemaId);
            return ApiSchemaRefreshResult.unchangedResult();
        }
    }

    private ApiSchemaRefreshResult persist(UUID connectorId, UUID organizationId, UUID schemaId,
                                           List<ApiOperation> candidate, String rawContent) {
        // Locked so a racing accept, filter edit or policy change waits for this short transaction (all
        // of them lock the row too). The row is dirtied only by an auto-accept (#1329), which goes
        // through accept's own chokepoint.
        var schema = schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId)
                .orElseThrow(() -> new ApiSchemaNotFoundException(schemaId));
        var now = clock.instant();
        schemaRepository.updateRefreshOutcome(schemaId, now, null);
        var hash = catalogDiff.contentHash(candidate);
        var existing = revisionRepository.findBySchemaIdAndContentHash(schemaId, hash);
        existing.ifPresent(revision -> revision.setLastSeenAt(now));
        var current = codec.readOperations(schema.getParsedOperations());
        if (hash.equals(catalogDiff.contentHash(current))) {
            // The upstream serves the governed catalog: any drift still open no longer exists.
            resolveOpenFindings(schemaId, now);
            return ApiSchemaRefreshResult.unchangedResult();
        }
        ApiSchemaRevisionEntity revision;
        Set<DriftKey> dismissedByAdmin;
        if (existing.isPresent()) {
            // The unique (schema_id, content_hash) constraint forces reuse of the row. An open finding
            // means its drift is still on screen; without one it is diffed again, because the same
            // document is fresh drift after an accept, or after the upstream came back to the governed
            // document (which closed its findings) and left it again.
            revision = existing.get();
            if (findingRepository.existsByRevisionIdAndStatus(revision.getId(), ApiSchemaDriftStatus.OPEN)) {
                return ApiSchemaRefreshResult.unchangedResult();
            }
            dismissedByAdmin = dismissedByAdminSinceLastAccept(schema, revision.getId());
        } else {
            dismissedByAdmin = Set.of();
            revision = new ApiSchemaRevisionEntity();
            revision.setId(UUID.randomUUID());
            revision.setSchemaId(schemaId);
            revision.setConnectorId(connectorId);
            revision.setContentHash(hash);
            revision.setRawContent(rawContent);
            revision.setParsedOperations(codec.writeOperations(candidate));
            revision.setOperationCount(candidate.size());
            revision.setFetchedAt(now);
            revision.setLastSeenAt(now);
            revisionRepository.save(revision);
        }

        var filter = codec.readFilter(schema);
        var findings = catalogDiff.diff(filterMatcher.apply(current, filter), filterMatcher.apply(candidate, filter))
                .stream()
                .filter(finding -> !dismissedByAdmin.contains(new DriftKey(finding.kind(), finding.operationId())))
                .toList();
        for (var finding : findings) {
            findingRepository.save(toFindingEntity(finding, organizationId, connectorId, schemaId,
                    revision.getId(), now));
        }
        // An admin's dismissal of this revision's drift is a human "no", and a revision accepted before
        // is one an admin rolled back from: neither is ever overridden automatically.
        var autoAccepted = schema.isAutoAcceptAdditions() && dismissedByAdmin.isEmpty()
                && revision.getAcceptedAt() == null
                && autoAccept(schema, revision, current, candidate, organizationId, now);
        if (!findings.isEmpty()) {
            eventPublisher.publishEvent(new ApiSchemaDriftDetectedEvent(schemaId, connectorId, organizationId,
                    revision.getId(), findings.size(), autoAccepted));
        } else if (existing.isPresent() && !autoAccepted) {
            return ApiSchemaRefreshResult.unchangedResult();
        }
        return new ApiSchemaRefreshResult(revision.getId(), findings.size(), false, autoAccepted);
    }

    /**
     * Accepts {@code revision} with no actor when the <em>unfiltered</em> diff is only added read
     * operations (#1329). Judged unfiltered because accept rewrites the full catalog: a removal or a
     * classification flip outside the import filter must never go live unreviewed. An added write
     * always leaves the revision for an admin.
     */
    private boolean autoAccept(ApiSchemaEntity schema, ApiSchemaRevisionEntity revision,
                               List<ApiOperation> current, List<ApiOperation> candidate, UUID organizationId,
                               Instant now) {
        var added = addedReadOperationIds(current, candidate);
        if (added.isEmpty() || anAdditionWasDismissedByAdmin(schema, added)) {
            return false;
        }
        // updateRefreshOutcome bypassed this managed instance; keep the whole-row UPDATE from undoing it.
        schema.setLastRefreshAt(now);
        schema.setLastRefreshError(null);
        var accepted = applyRevision(schema, revision, null, now);
        auditAutoAccept(accepted, organizationId, added);
        return true;
    }

    /**
     * The ids {@code candidate} adds, sorted, or empty unless every operation of {@code current} is
     * <em>identical</em> in {@code candidate} and every added one is a read. Judged on the whole
     * operation record, not on {@link OperationCatalogDiff}: the diff does not report a changed tag, an
     * un-deprecation or a shape going to or from unknown, and those are exactly the fields the import
     * filter reads — so a filter-hidden write could otherwise surface with no finding.
     */
    static List<String> addedReadOperationIds(List<ApiOperation> current, List<ApiOperation> candidate) {
        var before = byId(current);
        var after = byId(candidate);
        for (var entry : before.entrySet()) {
            if (!entry.getValue().equals(after.get(entry.getKey()))) {
                return List.of();
            }
        }
        var added = new ArrayList<String>();
        for (var entry : after.entrySet()) {
            if (!before.containsKey(entry.getKey())) {
                if (entry.getValue().write()) {
                    return List.of();
                }
                added.add(entry.getKey());
            }
        }
        return List.copyOf(added);
    }

    /** Keyed as {@link OperationCatalogDiff} keys a catalog: first occurrence per id, id-less dropped. */
    private static Map<String, ApiOperation> byId(List<ApiOperation> operations) {
        var byId = new TreeMap<String, ApiOperation>();
        operations.stream()
                .filter(op -> op != null && op.operationId() != null)
                .forEach(op -> byId.putIfAbsent(op.operationId(), op));
        return byId;
    }

    /** An admin dismissed the addition of one of these operations, on any revision, since the last accept. */
    private boolean anAdditionWasDismissedByAdmin(ApiSchemaEntity schema, List<String> added) {
        var lastAcceptedAt = lastAcceptedAt(schema);
        return findingRepository.findBySchemaIdAndKindAndStatusAndResolvedByIsNotNull(schema.getId(),
                        ApiSchemaDriftKind.OPERATION_ADDED, ApiSchemaDriftStatus.DISMISSED).stream()
                .filter(finding -> lastAcceptedAt == null || !finding.getCreatedAt().isBefore(lastAcceptedAt))
                .anyMatch(finding -> added.contains(finding.getOperationId()));
    }

    private Instant lastAcceptedAt(ApiSchemaEntity schema) {
        return schema.getCurrentRevisionId() == null ? null
                : revisionRepository.findById(schema.getCurrentRevisionId())
                        .map(ApiSchemaRevisionEntity::getAcceptedAt).orElse(null);
    }

    /**
     * Written after the catalog change commits: the audit log writes in its own transaction, and an
     * INSERT-only row must never record an accept that rolled back.
     */
    private void auditAutoAccept(AcceptedApiSchemaRevision accepted, UUID organizationId, List<String> added) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    recordAutoAccept(accepted, organizationId, added);
                }
            });
        } else {
            recordAutoAccept(accepted, organizationId, added);
        }
    }

    private void recordAutoAccept(AcceptedApiSchemaRevision accepted, UUID organizationId, List<String> added) {
        try {
            var metadata = new LinkedHashMap<String, Object>();
            metadata.put("trigger", "auto_accept");
            metadata.put("schema_id", accepted.schema().id().toString());
            metadata.put("revision_id", accepted.revision().id().toString());
            metadata.put("content_hash", accepted.revision().contentHash());
            metadata.put("operation_count", accepted.schema().operationCount());
            metadata.put("total_operation_count", accepted.schema().totalOperationCount());
            metadata.put("added_operation_ids", added);
            auditLogService.record(new AuditEntry(AuditAction.API_SCHEMA_REVISION_ACCEPTED,
                    AuditResourceType.API_CONNECTOR, accepted.schema().connectorId(), organizationId, null,
                    metadata, null, null));
        } catch (RuntimeException ex) {
            // Audit must never fail the refresh.
            log.warn("Failed to audit the auto-accept of API schema {}", accepted.schema().id(), ex);
        }
    }

    /**
     * Findings of {@code revisionId} an admin dismissed against the current catalog: they stay dismissed
     * until an accept changes the catalog. A system dismissal has no {@code resolved_by} and is not one.
     */
    private Set<DriftKey> dismissedByAdminSinceLastAccept(ApiSchemaEntity schema, UUID revisionId) {
        var lastAcceptedAt = lastAcceptedAt(schema);
        return findingRepository.findByRevisionIdAndStatusAndResolvedByIsNotNull(revisionId,
                        ApiSchemaDriftStatus.DISMISSED).stream()
                .filter(finding -> lastAcceptedAt == null || !finding.getCreatedAt().isBefore(lastAcceptedAt))
                .map(finding -> new DriftKey(finding.getKind(), finding.getOperationId()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** System resolution: no {@code resolved_by}. */
    private void resolveOpenFindings(UUID schemaId, Instant now) {
        for (var finding : findingRepository.findBySchemaIdAndStatus(schemaId, ApiSchemaDriftStatus.OPEN)) {
            finding.setStatus(ApiSchemaDriftStatus.DISMISSED);
            finding.setResolvedAt(now);
        }
    }

    private ApiSchemaDriftFindingEntity toFindingEntity(OperationDiffFinding finding, UUID organizationId,
                                                        UUID connectorId, UUID schemaId, UUID revisionId,
                                                        Instant now) {
        var detail = objectMapper.createObjectNode();
        detail.set("before", objectMapper.valueToTree(finding.before()));
        detail.set("after", objectMapper.valueToTree(finding.after()));
        var affectedGrants = 0;
        if (finding.kind() == ApiSchemaDriftKind.OPERATION_REMOVED) {
            // Read-only: the grants are reported for the admin to decide on, never modified.
            var users = userPermissionRepository.findIdsByConnectorIdAndAllowedOperation(
                    connectorId, finding.operationId());
            var groups = groupPermissionRepository.findIdsByConnectorIdAndAllowedOperation(
                    connectorId, finding.operationId());
            var grants = detail.putObject("affected_grants");
            var userArray = grants.putArray("users");
            users.forEach(id -> userArray.add(id.toString()));
            var groupArray = grants.putArray("groups");
            groups.forEach(id -> groupArray.add(id.toString()));
            affectedGrants = users.size() + groups.size();
        }
        var entity = new ApiSchemaDriftFindingEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setConnectorId(connectorId);
        entity.setSchemaId(schemaId);
        entity.setRevisionId(revisionId);
        entity.setKind(finding.kind());
        entity.setOperationId(finding.operationId());
        entity.setDetail(objectMapper.writeValueAsString(detail));
        entity.setAffectedGrantCount(affectedGrants);
        entity.setStatus(ApiSchemaDriftStatus.OPEN);
        entity.setCreatedAt(now);
        return entity;
    }

    private void recordFailure(UUID schemaId, String message) {
        var now = clock.instant();
        var error = message == null ? "Schema refresh failed" : message;
        var truncated = error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        transactionTemplate.executeWithoutResult(status ->
                schemaRepository.updateRefreshOutcome(schemaId, now, truncated));
    }

    @Override
    @Transactional
    public ApiSchemaView updateRefreshPolicy(UUID connectorId, UUID organizationId, UUID schemaId,
                                             Integer refreshIntervalMinutes, boolean autoAcceptAdditions) {
        requireConnector(connectorId, organizationId);
        // Locked: the whole-row save must never write back a catalog a concurrent accept replaced.
        var schema = schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId)
                .orElseThrow(() -> new ApiSchemaNotFoundException(schemaId));
        if (isBlank(schema.getSourceUrl())) {
            throw new ApiSchemaNotRefreshableException(schemaId);
        }
        schema.setRefreshIntervalMinutes(refreshIntervalMinutes);
        schema.setAutoAcceptAdditions(autoAcceptAdditions);
        return codec.toView(schemaRepository.save(schema));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiSchemaRevisionView> listRevisions(UUID connectorId, UUID organizationId, UUID schemaId) {
        requireConnector(connectorId, organizationId);
        requireSchema(connectorId, schemaId);
        return revisionRepository.findBySchemaIdOrderByFetchedAtDesc(schemaId).stream()
                .map(DefaultApiSchemaRevisionService::toRevisionView)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiSchemaDriftFindingView> listFindings(UUID connectorId, UUID organizationId,
                                                        ApiSchemaDriftStatus status) {
        requireConnector(connectorId, organizationId);
        var rows = status == null
                ? findingRepository.findByConnectorIdOrderByCreatedAtDesc(connectorId)
                : findingRepository.findByConnectorIdAndStatusOrderByCreatedAtDesc(connectorId, status);
        return rows.stream().map(this::toFindingView).toList();
    }

    @Override
    @Transactional
    public AcceptedApiSchemaRevision accept(UUID connectorId, UUID organizationId, UUID schemaId,
                                            UUID revisionId, UUID acceptedBy) {
        requireConnector(connectorId, organizationId);
        var schema = schemaRepository.findByIdAndConnectorIdForUpdate(schemaId, connectorId)
                .orElseThrow(() -> new ApiSchemaNotFoundException(schemaId));
        var revision = revisionRepository.findByIdAndSchemaId(revisionId, schemaId)
                .orElseThrow(() -> new ApiSchemaRevisionNotFoundException(revisionId));
        // Only the governed revision is "already accepted": after a rollback an earlier revision may be
        // accepted again. The row lock above makes this check race-free.
        if (revisionId.equals(schema.getCurrentRevisionId())) {
            throw new ApiSchemaRevisionAlreadyAcceptedException(revisionId);
        }
        return applyRevision(schema, revision, acceptedBy, clock.instant());
    }

    /**
     * The one write to the governed catalog, on a row-locked schema. {@code acceptedBy} {@code null} is
     * an auto-accept (#1329).
     */
    private AcceptedApiSchemaRevision applyRevision(ApiSchemaEntity schema, ApiSchemaRevisionEntity revision,
                                                    UUID acceptedBy, Instant now) {
        var schemaId = schema.getId();
        var operations = codec.readOperations(revision.getParsedOperations());
        // In place: the schema id, its filter and every reference to it stay valid.
        schema.setParsedOperations(revision.getParsedOperations());
        schema.setRawContent(revision.getRawContent());
        schema.setOperationCount(filterMatcher.apply(operations, codec.readFilter(schema)).size());
        schema.setCurrentRevisionId(revision.getId());
        revision.setAcceptedAt(now);
        revision.setAcceptedBy(acceptedBy);
        // Every open finding was computed against a catalog that no longer exists. A newer revision the
        // upstream still serves is re-diffed against the new catalog on the next refresh.
        for (var finding : findingRepository.findBySchemaIdAndStatus(schemaId, ApiSchemaDriftStatus.OPEN)) {
            // An auto-accept (#1329) went live with no human, so it never marks another revision's drift
            // ACCEPTED: the upstream has moved past it, which closes it the way a return to the governed
            // document does — a system dismissal.
            var autoAcceptOfOtherRevision = acceptedBy == null && !revision.getId().equals(finding.getRevisionId());
            finding.setStatus(autoAcceptOfOtherRevision
                    ? ApiSchemaDriftStatus.DISMISSED : ApiSchemaDriftStatus.ACCEPTED);
            finding.setResolvedAt(now);
            finding.setResolvedBy(acceptedBy);
        }
        var savedSchema = schemaRepository.save(schema);
        var savedRevision = revisionRepository.save(revision);
        return new AcceptedApiSchemaRevision(codec.toView(savedSchema), toRevisionView(savedRevision));
    }

    @Override
    @Transactional
    public boolean dismissFinding(UUID connectorId, UUID organizationId, UUID findingId, UUID resolvedBy) {
        requireConnector(connectorId, organizationId);
        var finding = findingRepository.findByIdAndConnectorId(findingId, connectorId)
                .orElseThrow(() -> new ApiSchemaDriftFindingNotFoundException(findingId));
        if (finding.getStatus() != ApiSchemaDriftStatus.OPEN) {
            return false;
        }
        finding.setStatus(ApiSchemaDriftStatus.DISMISSED);
        finding.setResolvedAt(clock.instant());
        finding.setResolvedBy(resolvedBy);
        findingRepository.save(finding);
        return true;
    }

    private void requireConnector(UUID connectorId, UUID organizationId) {
        connectorRepository.findByIdAndOrganizationId(connectorId, organizationId)
                .orElseThrow(() -> new ApiConnectorNotFoundException(connectorId));
    }

    private ApiSchemaEntity requireSchema(UUID connectorId, UUID schemaId) {
        return schemaRepository.findByIdAndConnectorId(schemaId, connectorId)
                .orElseThrow(() -> new ApiSchemaNotFoundException(schemaId));
    }

    private static ApiSchemaRevisionView toRevisionView(ApiSchemaRevisionEntity e) {
        return new ApiSchemaRevisionView(e.getId(), e.getSchemaId(), e.getContentHash(), e.getOperationCount(),
                e.getFetchedAt(), e.getLastSeenAt(), e.getAcceptedAt(), e.getAcceptedBy(),
                e.getAcceptedAt() != null && e.getAcceptedBy() == null);
    }

    private ApiSchemaDriftFindingView toFindingView(ApiSchemaDriftFindingEntity e) {
        var detail = objectMapper.readTree(e.getDetail() == null ? "{}" : e.getDetail());
        var grants = detail.path("affected_grants");
        return new ApiSchemaDriftFindingView(e.getId(), e.getSchemaId(), e.getRevisionId(), e.getKind(),
                e.getOperationId(), operation(detail.get("before")), operation(detail.get("after")),
                e.getAffectedGrantCount(), uuids(grants.path("users")), uuids(grants.path("groups")),
                e.getStatus(), e.getCreatedAt(), e.getResolvedAt(), e.getResolvedBy());
    }

    private ApiOperation operation(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode()
                ? null : objectMapper.treeToValue(node, ApiOperation.class);
    }

    private static List<UUID> uuids(JsonNode array) {
        var ids = new ArrayList<UUID>();
        if (array.isArray()) {
            array.forEach(node -> ids.add(UUID.fromString(node.asString())));
        }
        return List.copyOf(ids);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record RefreshSource(ApiSchemaType schemaType, String sourceUrl, UUID organizationId,
                                 ApiConnectorEntity connector) {
    }

    /** A diff yields at most one finding per kind and operation. */
    private record DriftKey(ApiSchemaDriftKind kind, String operationId) {
    }
}
