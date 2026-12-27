package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditChainUnverifiableException;
import com.bablsoft.accessflow.audit.api.AuditChainVerificationSummary;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogQuery;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditLogVerificationResult;
import com.bablsoft.accessflow.audit.api.AuditLogView;
import com.bablsoft.accessflow.audit.api.AuditMetadataContributor;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.SortOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
class DefaultAuditLogService implements AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(DefaultAuditLogService.class);

    static final String REASON_ANCHOR_HAS_PREVIOUS = "anchor_has_previous";
    static final String REASON_NULL_HASH_IN_CHAIN = "null_hash_in_chain";
    static final String REASON_PREVIOUS_HASH_MISMATCH = "previous_hash_mismatch";
    static final String REASON_CURRENT_HASH_MISMATCH = "current_hash_mismatch";
    static final String REASON_ROW_SECURITY_ENABLED = "row_security_enabled";
    static final String REASON_NOT_THE_AUDIT_TABLE = "not_the_audit_table";

    private final AuditLogRepository repository;
    private final ObjectMapper objectMapper;
    private final AuditChainHasher hasher;
    private final JdbcTemplate auditJdbcTemplate;
    private final TransactionTemplate auditTransactionTemplate;
    private final List<AuditMetadataContributor> contributors;
    private final AuditTable auditTable;

    // ObjectProvider, not List: a bare collection parameter demands at least one candidate bean,
    // which an audit-only slice (or a deployment with no contributor) does not have.
    DefaultAuditLogService(AuditLogRepository repository,
                           ObjectMapper objectMapper,
                           AuditChainHasher hasher,
                           @Qualifier("auditJdbcTemplate") JdbcTemplate auditJdbcTemplate,
                           @Qualifier("auditTransactionTemplate") TransactionTemplate auditTransactionTemplate,
                           ObjectProvider<AuditMetadataContributor> contributors,
                           AuditTable auditTable) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.hasher = hasher;
        this.auditJdbcTemplate = auditJdbcTemplate;
        this.auditTransactionTemplate = auditTransactionTemplate;
        this.contributors = contributors.orderedStream().toList();
        this.auditTable = auditTable;
    }

    @Override
    public UUID record(AuditEntry entry) {
        var orgId = entry.organizationId();
        long lockKey = orgId.getMostSignificantBits() ^ orgId.getLeastSignificantBits();
        var id = UUID.randomUUID();
        var serializedMetadata = serializeMetadata(mergeContributed(entry.metadata()));
        var metadataJson = AuditText.storableJson(serializedMetadata);
        var ipAddress = printedIpAddress(entry, id);
        var userAgent = AuditText.storable(entry.userAgent());
        if (!metadataJson.equals(serializedMetadata) || !Objects.equals(userAgent, entry.userAgent())) {
            // The text is whatever a request said, so it stays out of the log.
            log.warn("Audit row {} ({}, organization {}) carried U+0000 or an unpaired surrogate in its "
                    + "metadata or user agent; written with U+FFFD for the first and '?' for the second",
                    id, entry.action(), entry.organizationId());
        }
        // Named with its schema: a bare name goes wherever the connection's search_path leads.
        var table = auditTable.qualifiedName();

        auditTransactionTemplate.executeWithoutResult(status -> {
            // pg_advisory_xact_lock returns void — wrap in a ResultSetExtractor so the
            // single-null-column response from PostgreSQL doesn't trip queryForObject's
            // EmptyResultDataAccessException check.
            auditJdbcTemplate.query("SELECT pg_advisory_xact_lock(?)",
                    (ResultSetExtractor<Object>) rs -> null, lockKey);

            // The row's chain position is its (created_at, id) order, so the timestamp MUST
            // be taken while holding the advisory lock: a timestamp captured before lock
            // acquisition can commit out of created_at order under concurrent writers, which
            // forks the chain (verify() then reports previous_hash_mismatch).
            // clock_timestamp() rather than now() — now() is frozen at transaction start,
            // which also precedes the lock — and the DB clock keeps the order consistent
            // across app replicas. Truncated to microseconds so the value used in the HMAC
            // canonical form matches what verify() reads back from TIMESTAMPTZ.
            var createdAt = auditJdbcTemplate
                    .query("SELECT clock_timestamp()",
                            (ResultSetExtractor<Instant>) rs -> {
                                rs.next();
                                return rs.getObject(1, java.time.OffsetDateTime.class).toInstant();
                            })
                    .truncatedTo(ChronoUnit.MICROS);

            byte[] prevHash = auditJdbcTemplate.query(
                    "SELECT current_hash FROM " + table + " WHERE organization_id = ? "
                            + "ORDER BY created_at DESC, id DESC LIMIT 1",
                    (ResultSetExtractor<byte[]>) rs -> rs.next() ? rs.getBytes(1) : null,
                    orgId);

            var row = new AuditLogEntity();
            row.setId(id);
            row.setOrganizationId(orgId);
            row.setActorId(entry.actorId());
            row.setAction(entry.action().name());
            row.setResourceType(entry.resourceType().dbValue());
            row.setResourceId(entry.resourceId());
            row.setMetadata(metadataJson);
            row.setIpAddress(ipAddress);
            row.setUserAgent(userAgent);
            row.setCreatedAt(createdAt);
            row.setPreviousHash(prevHash);
            row.setCurrentHash(hasher.hash(row, prevHash));

            auditJdbcTemplate.update(con -> {
                var ps = con.prepareStatement(
                        "INSERT INTO " + table + " "
                                + "(id, organization_id, actor_id, action, resource_type, resource_id, "
                                + " metadata, ip_address, user_agent, created_at, previous_hash, current_hash) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::inet, ?, ?, ?, ?)");
                ps.setObject(1, row.getId());
                ps.setObject(2, row.getOrganizationId());
                if (row.getActorId() == null) {
                    ps.setNull(3, Types.OTHER);
                } else {
                    ps.setObject(3, row.getActorId());
                }
                ps.setString(4, row.getAction());
                ps.setString(5, row.getResourceType());
                if (row.getResourceId() == null) {
                    ps.setNull(6, Types.OTHER);
                } else {
                    ps.setObject(6, row.getResourceId());
                }
                ps.setString(7, row.getMetadata());
                ps.setString(8, row.getIpAddress());
                ps.setString(9, row.getUserAgent());
                ps.setTimestamp(10, Timestamp.from(row.getCreatedAt()));
                if (row.getPreviousHash() == null) {
                    ps.setNull(11, Types.BINARY);
                } else {
                    ps.setBytes(11, row.getPreviousHash());
                }
                ps.setBytes(12, row.getCurrentHash());
                return ps;
            });
        });
        return id;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<AuditLogView> query(UUID organizationId, AuditLogQuery filter,
                                            PageRequest pageRequest) {
        if (organizationId == null) {
            throw new IllegalArgumentException("organizationId is required");
        }
        var spec = AuditLogSpecifications.forQuery(organizationId,
                filter == null ? AuditLogQuery.empty() : filter);
        var page = repository.findAll(spec, toSpringPageable(pageRequest)).map(this::toView);
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    /** A requested sort replaces the specification's order, so it needs the {@code id} tie-breaker too. */
    private static Pageable toSpringPageable(PageRequest request) {
        if (request == null) {
            return Pageable.unpaged();
        }
        var sort = request.sort().isEmpty()
                ? Sort.unsorted()
                : Sort.by(request.sort().stream().map(DefaultAuditLogService::toSpringOrder).toList())
                        .and(Sort.by("id"));
        return org.springframework.data.domain.PageRequest.of(request.page(), request.size(), sort);
    }

    private static Sort.Order toSpringOrder(SortOrder sortOrder) {
        var direction = sortOrder.direction() == SortOrder.Direction.ASC
                ? Sort.Direction.ASC : Sort.Direction.DESC;
        return new Sort.Order(direction, sortOrder.property());
    }

    @Override
    @Transactional(readOnly = true)
    public AuditLogVerificationResult verify(UUID organizationId, Instant from, Instant to) {
        if (organizationId == null) {
            throw new IllegalArgumentException("organizationId is required");
        }
        long rowsChecked = 0;
        byte[] expectedPrev = null;
        boolean anchored = false;
        // Asked before the read as well: a view of that name has no table to report for its rows.
        if (!auditTable.is(repository.findReadRelationOid())) {
            return AuditLogVerificationResult.fail(0, null, null, REASON_NOT_THE_AUDIT_TABLE);
        }
        var spec = AuditLogSpecifications.forVerification(organizationId, from, to);
        var rows = repository.findForVerification(spec);
        // Under row-level security a policy can show this read other rows than it shows the next
        // statement, so the chain it was shown proves nothing. Asked after the read and in its
        // transaction: the read's lock on the table keeps it from being switched off in between.
        // The rows were read by the table's bare name. Each says which relation it came from; if any
        // came from another than the one the writer writes, they are not the audit log's rows.
        if (!rows.stream().map(AuditLogEntity::getTableOid).distinct().allMatch(auditTable::is)) {
            return AuditLogVerificationResult.fail(0, null, null, REASON_NOT_THE_AUDIT_TABLE);
        }
        if (repository.isRowSecurityEnabled()) {
            return AuditLogVerificationResult.fail(0, null, null, REASON_ROW_SECURITY_ENABLED);
        }
        for (AuditLogEntity row : rows) {
            if (!anchored) {
                if (row.getCurrentHash() == null) {
                    // pre-chain row written before V26 — skip without counting
                    continue;
                }
                if (row.getPreviousHash() != null) {
                    return AuditLogVerificationResult.fail(
                            rowsChecked, row.getId(), row.getCreatedAt(),
                            REASON_ANCHOR_HAS_PREVIOUS);
                }
                if (!hasher.verifies(row, null)) {
                    return AuditLogVerificationResult.fail(
                            rowsChecked, row.getId(), row.getCreatedAt(),
                            REASON_CURRENT_HASH_MISMATCH);
                }
                expectedPrev = row.getCurrentHash();
                anchored = true;
                rowsChecked++;
                continue;
            }
            if (row.getCurrentHash() == null || row.getPreviousHash() == null) {
                return AuditLogVerificationResult.fail(
                        rowsChecked, row.getId(), row.getCreatedAt(),
                        REASON_NULL_HASH_IN_CHAIN);
            }
            if (!Arrays.equals(row.getPreviousHash(), expectedPrev)) {
                return AuditLogVerificationResult.fail(
                        rowsChecked, row.getId(), row.getCreatedAt(),
                        REASON_PREVIOUS_HASH_MISMATCH);
            }
            if (!hasher.verifies(row, row.getPreviousHash())) {
                return AuditLogVerificationResult.fail(
                        rowsChecked, row.getId(), row.getCreatedAt(),
                        REASON_CURRENT_HASH_MISMATCH);
            }
            expectedPrev = row.getCurrentHash();
            rowsChecked++;
        }
        return AuditLogVerificationResult.ok(rowsChecked);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuditChainVerificationSummary> verifyAllOrganizations() {
        var organizationIds = repository.findDistinctOrganizationIds();
        // The list is read from the same table under the same policies, so it may be short or
        // empty, and then there is no outcome per organization to give.
        if (!auditTable.is(repository.findReadRelationOid())) {
            throw new AuditChainUnverifiableException(
                    "The name audit_log does not lead to the audit table, so the audit chain cannot be verified");
        }
        if (repository.isRowSecurityEnabled()) {
            throw new AuditChainUnverifiableException(
                    "Row-level security is switched on for audit_log, so the audit chain cannot be verified");
        }
        return organizationIds.stream()
                .map(orgId -> new AuditChainVerificationSummary(orgId, verify(orgId, null, null)))
                .toList();
    }

    /**
     * {@code ip_address} is {@code inet}: PostgreSQL refuses a value that is not an address, and
     * rewrites one it reads ({@code 0:0:0:0:0:0:0:1} becomes {@code ::1}), so the caller's text
     * can neither be inserted nor hashed as it is. The row is hashed and written with the form
     * PostgreSQL prints, and without an address when the value is not one — never dropped.
     */
    private static String printedIpAddress(AuditEntry entry, UUID rowId) {
        var printed = AuditIpAddress.canonical(entry.ipAddress());
        if (printed == null && entry.ipAddress() != null) {
            // The value is whatever a request said, so it stays out of the log.
            log.warn("Audit row {} ({}, organization {}) carried an ip_address that is not an IP address; "
                    + "written without one", rowId, entry.action(), entry.organizationId());
        }
        return printed;
    }

    /**
     * Contributed keys first, the entry's own keys last, so explicit metadata always wins on a
     * collision (a system row's {@code trigger=} is never clobbered by request provenance). Runs
     * before the advisory lock and before hashing, so the MAC covers what was contributed. A
     * throwing contributor loses only its own keys — never the row.
     */
    private Map<String, Object> mergeContributed(Map<String, Object> explicit) {
        if (contributors.isEmpty()) {
            return explicit;
        }
        var merged = new LinkedHashMap<String, Object>();
        for (var contributor : contributors) {
            try {
                var contributed = contributor.contribute();
                if (contributed != null) {
                    merged.putAll(contributed);
                }
            } catch (RuntimeException ex) {
                log.warn("Audit metadata contributor {} failed; writing the row without its keys",
                        contributor.getClass().getSimpleName(), ex);
            }
        }
        if (explicit != null) {
            merged.putAll(explicit);
        }
        return merged;
    }

    private String serializeMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        return objectMapper.writeValueAsString(metadata);
    }

    private Map<String, Object> deserializeMetadata(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        var parsed = (Map<String, Object>) objectMapper.readValue(json, Map.class);
        return new LinkedHashMap<>(parsed);
    }

    private AuditLogView toView(AuditLogEntity entity) {
        return new AuditLogView(
                entity.getId(),
                entity.getOrganizationId(),
                entity.getActorId(),
                AuditAction.valueOf(entity.getAction()),
                AuditResourceType.fromDbValue(entity.getResourceType()),
                entity.getResourceId(),
                deserializeMetadata(entity.getMetadata()),
                entity.getIpAddress(),
                entity.getUserAgent(),
                entity.getCreatedAt());
    }
}
