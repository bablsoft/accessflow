package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.QueryDetailView;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryRequestSnapshot;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SchemaFingerprintService;
import com.bablsoft.accessflow.core.api.SqlParseResult;
import com.bablsoft.accessflow.proxy.api.QueryParser;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotService;
import com.bablsoft.accessflow.workflow.api.QuerySnapshotView;
import com.bablsoft.accessflow.workflow.internal.persistence.entity.QuerySnapshotEntity;
import com.bablsoft.accessflow.workflow.internal.persistence.repo.QuerySnapshotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultQuerySnapshotService implements QuerySnapshotService {

    private final QuerySnapshotRepository repository;
    private final QueryRequestLookupService queryRequestLookupService;
    private final QueryParser queryParser;
    private final DatasourceAdminService datasourceAdminService;
    private final SchemaFingerprintService schemaFingerprintService;
    private final ObjectMapper objectMapper;

    @Override
    public void recordOnExecution(UUID queryRequestId, String effectiveSql) {
        try {
            if (repository.existsByQueryRequestId(queryRequestId)) {
                return;
            }
            var query = queryRequestLookupService.findById(queryRequestId).orElse(null);
            if (query == null) {
                log.warn("Snapshot skipped: query {} not found", queryRequestId);
                return;
            }
            var detail = queryRequestLookupService
                    .findDetailById(queryRequestId, query.organizationId())
                    .orElse(null);
            if (detail == null) {
                log.warn("Snapshot skipped: detail for query {} not found", queryRequestId);
                return;
            }
            var entity = build(query, detail);
            entity.setEffectiveSql(effectiveSql);
            repository.save(entity);
        } catch (DataIntegrityViolationException ex) {
            // Lost the UNIQUE(query_request_id) race against a concurrent/redelivered event — fine.
            log.debug("Snapshot for query {} already recorded (unique race)", queryRequestId);
        } catch (RuntimeException ex) {
            log.error("Failed to record execution snapshot for query {}", queryRequestId, ex);
        }
    }

    @Override
    public Optional<QuerySnapshotView> find(UUID queryRequestId, UUID organizationId) {
        return repository.findByQueryRequestIdAndOrganizationId(queryRequestId, organizationId)
                .map(QuerySnapshotMapper::toView);
    }

    @Override
    public List<QuerySnapshotView> findForPeriod(UUID organizationId, Instant from, Instant to,
                                                 UUID datasourceId, Set<QueryType> queryTypes,
                                                 int limit) {
        var pageable = PageRequest.of(0, Math.max(1, limit));
        var rows = queryTypes == null || queryTypes.isEmpty()
                ? repository.findForPeriod(organizationId, from, to, datasourceId, pageable)
                : repository.findForPeriodByType(organizationId, from, to, datasourceId, queryTypes,
                        names(queryTypes), pageable);
        return rows.stream().map(QuerySnapshotMapper::toView).toList();
    }

    private QuerySnapshotEntity build(QueryRequestSnapshot query, QueryDetailView detail) {
        var entity = new QuerySnapshotEntity();
        entity.setId(UUID.randomUUID());
        entity.setQueryRequestId(query.id());
        entity.setOrganizationId(query.organizationId());
        entity.setDatasourceId(query.datasourceId());
        entity.setSubmittedBy(query.submittedByUserId());
        entity.setSqlText(query.sqlText());
        entity.setQueryType(query.queryType());
        entity.setTransactional(query.transactional());
        entity.setDbType(detail.dbType());
        var parsed = parse(query, detail);
        entity.setReferencedTables(parsed == null
                ? new String[0] : parsed.referencedTables().toArray(String[]::new));
        entity.setStatementTypes(parsed == null ? null : names(parsed.statementTypes()));
        entity.setSchemaHash(computeSchemaHash(query));
        entity.setAiAnalysisJson(serialize(detail.aiAnalysis(), null));
        entity.setReviewDecisionsJson(serialize(
                detail.reviewDecisions() == null ? List.of() : detail.reviewDecisions(), "[]"));
        entity.setRowsAffected(detail.rowsAffected());
        entity.setExecutionDurationMs(detail.durationMs());
        entity.setExecutedAt(detail.updatedAt() != null ? detail.updatedAt() : Instant.now());
        return entity;
    }

    /** Null when the SQL does not parse again: the snapshot then records only what the request stored. */
    private SqlParseResult parse(QueryRequestSnapshot query, QueryDetailView detail) {
        try {
            return queryParser.parse(query.sqlText(), detail.dbType());
        } catch (RuntimeException ex) {
            log.debug("Could not re-parse SQL for snapshot of query {}; storing no referenced tables"
                    + " and no statement types", query.id());
            return null;
        }
    }

    private static String[] names(Set<QueryType> types) {
        return types.stream().sorted().map(QueryType::name).toArray(String[]::new);
    }

    private String computeSchemaHash(QueryRequestSnapshot query) {
        try {
            var schema = datasourceAdminService.introspectSchemaForSystem(
                    query.datasourceId(), query.organizationId());
            return schemaFingerprintService.fingerprint(schema);
        } catch (RuntimeException ex) {
            log.debug("Could not introspect schema for snapshot of query {}; schema hash is null",
                    query.id());
            return null;
        }
    }

    private String serialize(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (RuntimeException ex) {
            log.debug("Could not serialize snapshot sub-document; using fallback", ex);
            return fallback;
        }
    }
}
